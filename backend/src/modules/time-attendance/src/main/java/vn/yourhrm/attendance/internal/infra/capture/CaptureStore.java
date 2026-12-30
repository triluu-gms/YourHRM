package vn.yourhrm.attendance.internal.infra.capture;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.domain.capture.CheckInRules.Zone;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing.Normalised;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.Placement;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.Columns;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of online time capture (Dev2 ta-p2): connector columns of {@code att.device}, {@code att.device_connector_state},
 * {@code att.device_ingest_batch}, raw punches of the DEVICE / MOBILE / WEB / API sources, {@code att.geofence(_wifi)},
 * {@code att.punch_capture} and {@code att.punch_selfie}. Raw punches are only INSERTed here
 * ({@code ON CONFLICT DO NOTHING} on the dedup key) and a REVIEW punch is resolved once; sealed values are never read
 * in a list query.
 */
@Component
public class CaptureStore {

    private final AttDb db;

    public CaptureStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    // =========================================================================================== connector devices

    /** A device as the connector sees it. */
    public record ConnectorDevice(UUID id, String code, String terminalCode, UUID legalEntityId, UUID locationId,
            String timeZone, String connectorType, String adapterCode, boolean applyClockCorrection, String status,
            int version) {

        public boolean online() {
            return !"FILE_IMPORT".equals(connectorType);
        }
    }

    public record ConnectorState(UUID deviceId, Integer clockOffsetSec, Instant clockCheckedAt,
            Instant clockDriftAlertedAt, Instant lastHeartbeatAt, Instant lastBatchAt, String agentVersion,
            Integer bufferedCount, Instant oldestBufferedAt) {
    }

    private static final String DEVICE_COLUMNS = """
            select d.id, d.code, d.terminal_code, d.legal_entity_id, d.location_id, d.time_zone, d.connector_type,
                   d.adapter_code, d.apply_clock_correction, d.status, d.version
              from att.device d
            """;

    private static ConnectorDevice device(ResultSet rs, int n) throws SQLException {
        return new ConnectorDevice(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("terminal_code"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("location_id", UUID.class),
                rs.getString("time_zone"), rs.getString("connector_type"), rs.getString("adapter_code"),
                rs.getBoolean("apply_clock_correction"), rs.getString("status"), rs.getInt("version"));
    }

    public Optional<ConnectorDevice> device(UUID id) {
        return db.jdbc().sql(DEVICE_COLUMNS + " where d.tenant_id = :t and d.id = :id").param("t", tenant())
                .param("id", id).query(CaptureStore::device).optional();
    }

    /** By device code (exact, upper case) or terminal code. */
    public Optional<ConnectorDevice> deviceByCode(String code) {
        return db.jdbc().sql(DEVICE_COLUMNS + """
                         where d.tenant_id = :t and (d.code = upper(:c) or d.terminal_code = :c)
                         order by (d.code = upper(:c)) desc limit 1""")
                .param("t", tenant()).param("c", code.strip()).query(CaptureStore::device).optional();
    }

    public List<ConnectorDevice> onlineDevices(ScopePredicate scope) {
        SqlFragment f = scope.toSql(new Columns("d.legal_entity_id", null, "d.location_id", null), "sc");
        return db.jdbc().sql(DEVICE_COLUMNS + " where d.tenant_id = :t and d.connector_type <> 'FILE_IMPORT' and "
                        + f.sql() + " order by d.code")
                .param("t", tenant()).params(f.params()).query(CaptureStore::device).list();
    }

    public boolean setConnector(UUID id, int version, String connectorType, String adapterCode,
            boolean applyCorrection) {
        return db.jdbc().sql("""
                        update att.device set connector_type = :ct, adapter_code = :ad, apply_clock_correction = :cc,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("t", tenant()).param("id", id).param("v", version).param("ct", connectorType)
                .param("ad", adapterCode).param("cc", applyCorrection).param("by", actor()).update() == 1;
    }

    public Optional<ConnectorState> state(UUID deviceId) {
        return db.jdbc().sql("""
                        select device_id, clock_offset_sec, clock_checked_at, clock_drift_alerted_at, last_heartbeat_at,
                               last_batch_at, agent_version, buffered_count, oldest_buffered_at
                          from att.device_connector_state where tenant_id = :t and device_id = :d""")
                .param("t", tenant()).param("d", deviceId)
                .query((rs, n) -> {
                    int off = rs.getInt("clock_offset_sec");
                    Integer offset = rs.wasNull() ? null : off;
                    int buf = rs.getInt("buffered_count");
                    Integer buffered = rs.wasNull() ? null : buf;
                    return new ConnectorState(rs.getObject("device_id", UUID.class), offset,
                            instant(rs, "clock_checked_at"), instant(rs, "clock_drift_alerted_at"),
                            instant(rs, "last_heartbeat_at"), instant(rs, "last_batch_at"),
                            rs.getString("agent_version"), buffered, instant(rs, "oldest_buffered_at"));
                })
                .optional();
    }

    /** Records a heartbeat (offset null when the agent sent no clock). */
    public void heartbeat(UUID deviceId, Integer offsetSec, String agentVersion, Integer buffered,
            Instant oldestBuffered) {
        db.jdbc().sql("""
                        insert into att.device_connector_state as s (tenant_id, device_id, clock_offset_sec,
                               clock_checked_at, last_heartbeat_at, agent_version, buffered_count, oldest_buffered_at)
                        values (:t, :d, :off, case when cast(:off as int) is not null then now() end, now(), :v, :b, :o)
                        on conflict (tenant_id, device_id) do update
                           set clock_offset_sec = coalesce(excluded.clock_offset_sec, s.clock_offset_sec),
                               clock_checked_at = coalesce(excluded.clock_checked_at, s.clock_checked_at),
                               last_heartbeat_at = now(), agent_version = coalesce(excluded.agent_version,
                               s.agent_version), buffered_count = excluded.buffered_count,
                               oldest_buffered_at = excluded.oldest_buffered_at, updated_at = now()""")
                .param("t", tenant()).param("d", deviceId).param("off", offsetSec).param("v", agentVersion)
                .param("b", buffered).param("o", utc(oldestBuffered)).update();
    }

    /** Records a received batch and its measured clock offset. */
    public void batchReceived(UUID deviceId, Integer offsetSec) {
        db.jdbc().sql("""
                        insert into att.device_connector_state as s (tenant_id, device_id, clock_offset_sec,
                               clock_checked_at, last_batch_at)
                        values (:t, :d, :off, case when cast(:off as int) is not null then now() end, now())
                        on conflict (tenant_id, device_id) do update
                           set clock_offset_sec = coalesce(excluded.clock_offset_sec, s.clock_offset_sec),
                               clock_checked_at = coalesce(excluded.clock_checked_at, s.clock_checked_at),
                               last_batch_at = now(), updated_at = now()""")
                .param("t", tenant()).param("d", deviceId).param("off", offsetSec).update();
    }

    /** Marks a drift alert; false when one was already raised in the last 24 hours (at most one a day). */
    public boolean markDriftAlert(UUID deviceId) {
        return db.jdbc().sql("""
                        update att.device_connector_state set clock_drift_alerted_at = now(), updated_at = now()
                         where tenant_id = :t and device_id = :d
                           and (clock_drift_alerted_at is null or clock_drift_alerted_at < now() - interval '24 hours')""")
                .param("t", tenant()).param("d", deviceId).update() == 1;
    }

    // ================================================================================================ batches

    public record BatchReceipt(UUID id, UUID deviceId, String batchKey, String source, Instant receivedAt,
            int itemCount, int insertedCount, int duplicateCount, int mergedCount, int quarantinedCount,
            int rejectedCount, Integer clockOffsetSec) {
    }

    private static BatchReceipt receipt(ResultSet rs, int n) throws SQLException {
        int off = rs.getInt("clock_offset_sec");
        return new BatchReceipt(rs.getObject("id", UUID.class), rs.getObject("device_id", UUID.class),
                rs.getString("batch_key"), rs.getString("source"), instant(rs, "received_at"), rs.getInt("item_count"),
                rs.getInt("inserted_count"), rs.getInt("duplicate_count"), rs.getInt("merged_count"),
                rs.getInt("quarantined_count"), rs.getInt("rejected_count"), rs.wasNull() ? null : off);
    }

    public Optional<BatchReceipt> batch(UUID deviceId, String batchKey) {
        return db.jdbc().sql("""
                        select id, device_id, batch_key, source, received_at, item_count, inserted_count,
                               duplicate_count, merged_count, quarantined_count, rejected_count, clock_offset_sec
                          from att.device_ingest_batch
                         where tenant_id = :t and scope_key = coalesce(cast(:d as uuid),
                               '00000000-0000-0000-0000-000000000000'::uuid) and batch_key = :k""")
                .param("t", tenant()).param("d", deviceId).param("k", batchKey).query(CaptureStore::receipt)
                .optional();
    }

    public List<BatchReceipt> batchesOfDevice(UUID deviceId, int limit) {
        return db.jdbc().sql("""
                        select id, device_id, batch_key, source, received_at, item_count, inserted_count,
                               duplicate_count, merged_count, quarantined_count, rejected_count, clock_offset_sec
                          from att.device_ingest_batch where tenant_id = :t and device_id = :d
                         order by received_at desc limit :l""")
                .param("t", tenant()).param("d", deviceId).param("l", limit).query(CaptureStore::receipt).list();
    }

    /** The receipt of a batch; the caller inserts it before its punches (they reference it). */
    public record NewBatch(UUID id, UUID deviceId, String batchKey, String source, String adapterCode,
            String clientRef, Instant deviceClockAt, Integer clockOffsetSec, int itemCount, int inserted,
            int duplicates, int merged, int quarantined, int rejected, Instant firstPunchAt, Instant lastPunchAt) {
    }

    /** Inserts the receipt; false when another request stored the same batch meanwhile. */
    public boolean insertBatch(NewBatch b) {
        return db.jdbc().sql("""
                        insert into att.device_ingest_batch (tenant_id, id, device_id, batch_key, source, adapter_code,
                               client_ref, device_clock_at, clock_offset_sec, item_count, inserted_count,
                               duplicate_count, merged_count, quarantined_count, rejected_count, first_punch_at,
                               last_punch_at, created_by)
                        values (:t, :id, :d, :k, :src, :ad, :cr, :dc, :off, :n, :ins, :dup, :mer, :q, :rej, :f, :l, :by)
                        on conflict (tenant_id, scope_key, batch_key) do nothing""")
                .param("t", tenant()).param("id", b.id()).param("d", b.deviceId()).param("k", b.batchKey())
                .param("src", b.source()).param("ad", b.adapterCode()).param("cr", b.clientRef())
                .param("dc", utc(b.deviceClockAt())).param("off", b.clockOffsetSec()).param("n", b.itemCount())
                .param("ins", b.inserted()).param("dup", b.duplicates()).param("mer", b.merged())
                .param("q", b.quarantined()).param("rej", b.rejected()).param("f", utc(b.firstPunchAt()))
                .param("l", utc(b.lastPunchAt())).param("by", actor()).update() == 1;
    }

    // ============================================================================================== raw punches

    /** A raw punch of an online source. */
    public record OnlinePunch(Normalised n, Instant punchAt, Integer clockOffsetSec, String source, UUID deviceId,
            String terminalCode, String enrolId, String direction, String verifyMethod, UUID batchId, UUID captureId,
            UUID employmentId, Placement placement, UUID mappingId, String status, UUID mergedInto) {
    }

    /** Inserts the punch unless its dedup key exists; the new id, or empty for a duplicate. */
    public Optional<UUID> insertPunch(OnlinePunch p) {
        Placement pl = p.placement();
        return db.jdbc().sql("""
                        insert into att.raw_punch (tenant_id, id, work_date_hint, punch_at, local_ts, tz_name, source,
                               device_id, terminal_code, enrol_id, direction, verify_method, dedup_key,
                               ingest_batch_id, capture_id, employment_id, legal_entity_id, org_unit_id,
                               enrolment_mapping_id, validation_status, merged_into_id, clock_offset_sec, matched_at,
                               matched_by, created_by)
                        values (:t, :id, :hint, :at, :local, :tz, :src, :dev, :term, :enrol, :dir, :verify, :key,
                               :batch, :cap, :emp, :le, :ou, :map, :st, :merged, :off,
                               case when :st in ('VALID', 'MERGED') then now() end,
                               case when :st in ('VALID', 'MERGED') then cast(:by as uuid) end, :by)
                        on conflict (tenant_id, dedup_key, work_date_hint) do nothing
                        returning id""")
                .param("t", tenant()).param("id", Ids.newId()).param("hint", p.n().workDateHint())
                .param("at", utc(p.punchAt())).param("local", p.n().localTs()).param("tz", p.n().tzName())
                .param("src", p.source()).param("dev", p.deviceId()).param("term", p.terminalCode())
                .param("enrol", p.enrolId()).param("dir", p.direction()).param("verify", p.verifyMethod())
                .param("key", p.n().dedupKey()).param("batch", p.batchId()).param("cap", p.captureId())
                .param("emp", p.employmentId()).param("le", pl == null ? null : pl.legalEntityId())
                .param("ou", pl == null ? null : pl.orgUnitId()).param("map", p.mappingId()).param("st", p.status())
                .param("merged", p.mergedInto()).param("off", p.clockOffsetSec()).param("by", actor())
                .query(UUID.class).optional();
    }

    /**
     * The {@code [from, to)} ranges of the existing monthly partitions of {@code att.raw_punch} (read from the catalog,
     * so a punch in a month without a partition is refused before the INSERT would abort the batch's transaction).
     */
    public List<LocalDate[]> punchPartitions() {
        return db.jdbc().sql("""
                        select pg_get_expr(c.relpartbound, c.oid) from pg_inherits i
                          join pg_class c on c.oid = i.inhrelid
                         where i.inhparent = 'att.raw_punch'::regclass""")
                .query(String.class).list().stream().map(CaptureStore::bounds).filter(java.util.Objects::nonNull)
                .toList();
    }

    private static final java.util.regex.Pattern BOUNDS = java.util.regex.Pattern.compile(
            "FROM \\('(\\d{4}-\\d{2}-\\d{2})'\\) TO \\('(\\d{4}-\\d{2}-\\d{2})'\\)");

    static LocalDate[] bounds(String expr) {
        java.util.regex.Matcher m = expr == null ? null : BOUNDS.matcher(expr);
        return m != null && m.find() ? new LocalDate[] {LocalDate.parse(m.group(1)), LocalDate.parse(m.group(2))}
                : null;
    }

    /** VALID punches of an employment with hint in {@code [from, to]}: id and UTC time (merge window check). */
    public List<Object[]> validPunches(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select p.id, p.punch_at from att.raw_punch p
                         where p.tenant_id = :t and p.employment_id = :e and p.work_date_hint between :f and :to
                           and p.validation_status = 'VALID'
                           and not exists (select 1 from att.punch_import_void pv
                                            where pv.tenant_id = p.tenant_id and pv.import_job_id = p.import_job_id)""")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), instant(rs, "punch_at")}).list();
    }

    /** Resolves a REVIEW punch to VALID or IGNORED (once; the guard refuses a second change). */
    public boolean resolveReview(UUID punchId, LocalDate hint, String status) {
        return db.jdbc().sql("""
                        update att.raw_punch set validation_status = :st, matched_at = now(), matched_by = :by
                         where tenant_id = :t and id = :id and work_date_hint = :h and validation_status = 'REVIEW'""")
                .param("t", tenant()).param("id", punchId).param("h", hint).param("st", status).param("by", actor())
                .update() == 1;
    }

    // ================================================================================================ geofences

    public record GeofenceRow(UUID id, String code, String name, UUID legalEntityId, UUID locationId,
            BigDecimal latitude, BigDecimal longitude, Integer radiusM, String status, int version,
            List<Wifi> wifi) {
    }

    public record Wifi(UUID id, String ssid, String bssid) {
    }

    public record GeofenceData(String code, String name, UUID legalEntityId, UUID locationId, BigDecimal latitude,
            BigDecimal longitude, Integer radiusM, String status) {
    }

    private static final String GEOFENCE_COLUMNS = """
            select g.id, g.code, g.name, g.legal_entity_id, g.location_id, g.latitude, g.longitude, g.radius_m,
                   g.status, g.version
              from att.geofence g
            """;

    private List<GeofenceRow> withWifi(List<GeofenceRow> rows) {
        if (rows.isEmpty()) {
            return rows;
        }
        Map<UUID, List<Wifi>> wifi = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select geofence_id, id, ssid, bssid from att.geofence_wifi
                         where tenant_id = :t and geofence_id in (:ids) order by ssid nulls last, bssid""")
                .param("t", tenant()).param("ids", rows.stream().map(GeofenceRow::id).toList())
                .query((rs, n) -> {
                    wifi.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.ArrayList<>())
                            .add(new Wifi(rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)));
                    return 0;
                }).list();
        return rows.stream().map(r -> new GeofenceRow(r.id(), r.code(), r.name(), r.legalEntityId(), r.locationId(),
                r.latitude(), r.longitude(), r.radiusM(), r.status(), r.version(),
                List.copyOf(wifi.getOrDefault(r.id(), List.of())))).toList();
    }

    private static GeofenceRow geofence(ResultSet rs, int n) throws SQLException {
        int r = rs.getInt("radius_m");
        Integer radius = rs.wasNull() ? null : r;
        return new GeofenceRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("location_id", UUID.class),
                rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"), radius, rs.getString("status"),
                rs.getInt("version"), List.of());
    }

    public List<GeofenceRow> geofences(ScopePredicate scope, UUID legalEntityId) {
        SqlFragment f = scope.toSql(new Columns("g.legal_entity_id", null, "g.location_id", null), "sc");
        return withWifi(db.jdbc().sql(GEOFENCE_COLUMNS + """
                         where g.tenant_id = :t and (cast(:le as uuid) is null or g.legal_entity_id = :le)
                        """ + " and " + f.sql() + " order by g.code")
                .param("t", tenant()).param("le", legalEntityId).params(f.params()).query(CaptureStore::geofence)
                .list());
    }

    public Optional<GeofenceRow> geofence(UUID id) {
        return withWifi(db.jdbc().sql(GEOFENCE_COLUMNS + " where g.tenant_id = :t and g.id = :id")
                .param("t", tenant()).param("id", id).query(CaptureStore::geofence).list()).stream().findFirst();
    }

    public UUID insertGeofence(GeofenceData d) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into att.geofence (tenant_id, id, code, name, legal_entity_id, location_id, latitude,
                                   longitude, radius_m, status, created_by, updated_by)
                            values (:t, :id, :code, :name, :le, :loc, :lat, :lng, :r, :st, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", d.code()).param("name", d.name())
                    .param("le", d.legalEntityId()).param("loc", d.locationId()).param("lat", d.latitude())
                    .param("lng", d.longitude()).param("r", d.radiusM()).param("st", d.status()).param("by", actor())
                    .update();
        } catch (DataIntegrityViolationException e) {
            throw duplicate(e);
        }
        return id;
    }

    public boolean updateGeofence(UUID id, int version, GeofenceData d) {
        try {
            return db.jdbc().sql("""
                            update att.geofence set code = :code, name = :name, legal_entity_id = :le, location_id = :loc,
                                   latitude = :lat, longitude = :lng, radius_m = :r, status = :st, updated_by = :by,
                                   version = version + 1
                             where tenant_id = :t and id = :id and version = :v""")
                    .param("t", tenant()).param("id", id).param("v", version).param("code", d.code())
                    .param("name", d.name()).param("le", d.legalEntityId()).param("loc", d.locationId())
                    .param("lat", d.latitude()).param("lng", d.longitude()).param("r", d.radiusM())
                    .param("st", d.status()).param("by", actor()).update() == 1;
        } catch (DataIntegrityViolationException e) {
            throw duplicate(e);
        }
    }

    public void replaceWifi(UUID geofenceId, List<Wifi> wifi) {
        db.jdbc().sql("delete from att.geofence_wifi where tenant_id = :t and geofence_id = :g")
                .param("t", tenant()).param("g", geofenceId).update();
        for (Wifi w : wifi) {
            db.jdbc().sql("""
                            insert into att.geofence_wifi (tenant_id, id, geofence_id, ssid, bssid, created_by)
                            values (:t, :id, :g, :s, :b, :by) on conflict do nothing""")
                    .param("t", tenant()).param("id", Ids.newId()).param("g", geofenceId).param("s", w.ssid())
                    .param("b", w.bssid()).param("by", actor()).update();
        }
    }

    private static RuntimeException duplicate(DataIntegrityViolationException e) {
        if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("geofence_code_uq")) {
            return ApiException.conflict("geofence-code-taken", "Another check-in zone already has this code");
        }
        throw e;
    }

    /**
     * Active zones that apply to a check-in at {@code locationId} of {@code legalEntityId}: the location's own zones and
     * the legal entity's zones without a location; a zone without its own centre takes the location's coordinates and
     * radius as projected from Core (version in effect on {@code date}).
     */
    public List<Zone> zonesFor(UUID legalEntityId, UUID locationId, LocalDate date) {
        List<Object[]> rows = db.jdbc().sql("""
                        select g.id, coalesce(g.latitude, l.latitude), coalesce(g.longitude, l.longitude),
                               case when g.latitude is null and g.radius_m is null then l.geofence_radius_m
                                    else g.radius_m end
                          from att.geofence g
                          left join lateral (select x.latitude, x.longitude, x.geofence_radius_m
                                               from att.ext_core_location x
                                              where x.tenant_id = g.tenant_id
                                                and x.location_id = coalesce(g.location_id, cast(:loc as uuid))
                                              order by (x.valid_during @> cast(:d as date)) desc, x.valid_from desc
                                              limit 1) l on true
                         where g.tenant_id = :t and g.status = 'ACTIVE' and g.legal_entity_id = :le
                           and (g.location_id is null or g.location_id = cast(:loc as uuid))""")
                .param("t", tenant()).param("le", legalEntityId).param("loc", locationId).param("d", date)
                .query((rs, n) -> {
                    BigDecimal lat = rs.getBigDecimal(2);
                    BigDecimal lng = rs.getBigDecimal(3);
                    int r = rs.getInt(4);
                    Integer radius = rs.wasNull() ? null : r;
                    return new Object[] {rs.getObject(1, UUID.class), lat == null ? null : lat.doubleValue(),
                            lng == null ? null : lng.doubleValue(), lat == null ? null : radius};
                }).list();
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<UUID, Set<String>> ssids = new LinkedHashMap<>();
        Map<UUID, Set<String>> bssids = new LinkedHashMap<>();
        db.jdbc().sql("select geofence_id, ssid, bssid from att.geofence_wifi where tenant_id = :t and geofence_id in (:ids)")
                .param("t", tenant()).param("ids", rows.stream().map(r -> (UUID) r[0]).toList())
                .query((rs, n) -> {
                    UUID g = rs.getObject(1, UUID.class);
                    if (rs.getString(2) != null) {
                        ssids.computeIfAbsent(g, k -> new LinkedHashSet<>()).add(rs.getString(2));
                    }
                    if (rs.getString(3) != null) {
                        bssids.computeIfAbsent(g, k -> new LinkedHashSet<>()).add(rs.getString(3));
                    }
                    return 0;
                }).list();
        return rows.stream().map(r -> new Zone((UUID) r[0], (Double) r[1], (Double) r[2], (Integer) r[3],
                Set.copyOf(ssids.getOrDefault((UUID) r[0], Set.of())),
                Set.copyOf(bssids.getOrDefault((UUID) r[0], Set.of())))).toList();
    }

    /** Employee category of the employment's line on {@code date} (web check-in groups, BR-ATT-024). */
    public Optional<String> employeeCategory(UUID employmentId, LocalDate date) {
        return db.jdbc().sql("""
                        select employee_category_code from att.ext_hr_assignment
                         where tenant_id = :t and employment_id = :e and valid_during @> cast(:d as date)
                         order by (assignment_type = 'PRIMARY') desc, valid_from limit 1""")
                .param("t", tenant()).param("e", employmentId).param("d", date).query(String.class).optional();
    }

    // ================================================================================================= captures

    public record CaptureRow(UUID id, UUID employmentId, UUID personId, String channel, String clientRef,
            Instant capturedAt, Instant clientCapturedAt, UUID legalEntityId, UUID locationId, String direction,
            String outcome, List<String> reasons, UUID geofenceId, Integer distanceM, Integer accuracyM,
            Boolean wifiMatched, Boolean ipAllowed, boolean mockLocation, List<String> integrityFlags,
            UUID selfieId, UUID rawPunchId, LocalDate punchHint, String reviewStatus, Instant reviewedAt,
            UUID reviewedBy, String reviewNote, LocalDate purgeAfter, Instant purgedAt) {
    }

    private static final String CAPTURE_COLUMNS = """
            select c.id, c.employment_id, c.person_id, c.channel, c.client_ref, c.captured_at, c.client_captured_at,
                   c.legal_entity_id, c.location_id, c.direction, c.outcome, c.reasons, c.geofence_id, c.distance_m,
                   c.accuracy_m, c.wifi_matched, c.ip_allowed, c.mock_location, c.integrity_flags, c.selfie_id,
                   c.raw_punch_id, c.punch_hint, c.review_status, c.reviewed_at, c.reviewed_by, c.review_note,
                   c.purge_after, c.purged_at
              from att.punch_capture c
            """;

    private static Integer integer(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    private static Boolean bool(ResultSet rs, String col) throws SQLException {
        boolean v = rs.getBoolean(col);
        return rs.wasNull() ? null : v;
    }

    private static List<String> texts(ResultSet rs, String col) throws SQLException {
        java.sql.Array a = rs.getArray(col);
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }

    private static CaptureRow capture(ResultSet rs, int n) throws SQLException {
        return new CaptureRow(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getString("channel"), rs.getString("client_ref"),
                instant(rs, "captured_at"), instant(rs, "client_captured_at"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("location_id", UUID.class),
                rs.getString("direction"), rs.getString("outcome"), texts(rs, "reasons"),
                rs.getObject("geofence_id", UUID.class), integer(rs, "distance_m"), integer(rs, "accuracy_m"),
                bool(rs, "wifi_matched"), bool(rs, "ip_allowed"), rs.getBoolean("mock_location"),
                texts(rs, "integrity_flags"), rs.getObject("selfie_id", UUID.class),
                rs.getObject("raw_punch_id", UUID.class), rs.getObject("punch_hint", LocalDate.class),
                rs.getString("review_status"), instant(rs, "reviewed_at"), rs.getObject("reviewed_by", UUID.class),
                rs.getString("review_note"), rs.getObject("purge_after", LocalDate.class), instant(rs, "purged_at"));
    }

    public Optional<CaptureRow> capture(UUID id) {
        return db.jdbc().sql(CAPTURE_COLUMNS + " where c.tenant_id = :t and c.id = :id").param("t", tenant())
                .param("id", id).query(CaptureStore::capture).optional();
    }

    public Optional<CaptureRow> captureByClientRef(UUID employmentId, String clientRef) {
        return db.jdbc().sql(CAPTURE_COLUMNS + " where c.tenant_id = :t and c.employment_id = :e and c.client_ref = :r")
                .param("t", tenant()).param("e", employmentId).param("r", clientRef).query(CaptureStore::capture)
                .optional();
    }

    public List<CaptureRow> capturesOfEmployment(UUID employmentId, Instant from, Instant to, int limit) {
        return db.jdbc().sql(CAPTURE_COLUMNS + """
                         where c.tenant_id = :t and c.employment_id = :e and c.captured_at >= :f and c.captured_at < :to
                         order by c.captured_at desc limit :l""")
                .param("t", tenant()).param("e", employmentId).param("f", utc(from)).param("to", utc(to))
                .param("l", limit).query(CaptureStore::capture).list();
    }

    /** Captures in {@code [from, to)} (server time) in the caller's scope, optionally only those awaiting review. */
    public List<CaptureRow> captures(Instant from, Instant to, String reviewStatus, String outcome,
            ScopePredicate scope, int limit, int offset) {
        SqlFragment f = scope.toSql(new Columns("c.legal_entity_id", null, "c.location_id", "c.employment_id"), "sc");
        return db.jdbc().sql(CAPTURE_COLUMNS + """
                         where c.tenant_id = :t and c.captured_at >= :f and c.captured_at < :to
                           and (cast(:rs as text) is null or c.review_status = :rs)
                           and (cast(:o as text) is null or c.outcome = :o)
                        """ + " and " + f.sql() + " order by c.captured_at, c.id limit :l offset :off")
                .param("t", tenant()).param("f", utc(from)).param("to", utc(to)).param("rs", reviewStatus)
                .param("o", outcome).params(f.params()).param("l", limit).param("off", offset)
                .query(CaptureStore::capture).list();
    }

    public record NewCapture(UUID id, UUID employmentId, UUID personId, String channel, String clientRef,
            Instant capturedAt, Instant clientCapturedAt, UUID legalEntityId, UUID locationId, String direction,
            String outcome, List<String> reasons, UUID geofenceId, Integer distanceM, Integer accuracyM,
            Boolean wifiMatched, Boolean ipAllowed, boolean mockLocation, List<String> integrityFlags, byte[] geoEnc,
            byte[] ipEnc, Integer keyVersion, UUID selfieId, UUID rawPunchId, LocalDate punchHint,
            String reviewStatus, LocalDate purgeAfter) {
    }

    /** Inserts a capture; false when the same client reference was stored meanwhile (concurrent replay). */
    public boolean insertCapture(NewCapture c) {
        return db.jdbc().sql("""
                        insert into att.punch_capture (tenant_id, id, employment_id, person_id, channel, client_ref,
                               captured_at, client_captured_at, legal_entity_id, location_id, direction, outcome,
                               reasons, geofence_id, distance_m, accuracy_m, wifi_matched, ip_allowed, mock_location,
                               integrity_flags, geo_enc, ip_enc, key_version, selfie_id, raw_punch_id, punch_hint,
                               review_status, purge_after, created_by)
                        values (:t, :id, :e, :p, :ch, :ref, :at, :cat, :le, :loc, :dir, :o, :reasons, :g, :dist, :acc,
                               :wifi, :ip, :mock, :flags, :geo, :ipenc, :kv, :selfie, :punch, :hint, :rs, :purge, :by)
                        on conflict (tenant_id, employment_id, client_ref) do nothing""")
                .param("t", tenant()).param("id", c.id()).param("e", c.employmentId()).param("p", c.personId())
                .param("ch", c.channel()).param("ref", c.clientRef()).param("at", utc(c.capturedAt()))
                .param("cat", utc(c.clientCapturedAt())).param("le", c.legalEntityId()).param("loc", c.locationId())
                .param("dir", c.direction()).param("o", c.outcome()).param("reasons", c.reasons().toArray(String[]::new))
                .param("g", c.geofenceId()).param("dist", c.distanceM()).param("acc", c.accuracyM())
                .param("wifi", c.wifiMatched()).param("ip", c.ipAllowed()).param("mock", c.mockLocation())
                .param("flags", c.integrityFlags().toArray(String[]::new)).param("geo", c.geoEnc())
                .param("ipenc", c.ipEnc()).param("kv", c.keyVersion()).param("selfie", c.selfieId())
                .param("punch", c.rawPunchId()).param("hint", c.punchHint()).param("rs", c.reviewStatus())
                .param("purge", c.purgeAfter()).param("by", actor()).update() == 1;
    }

    /** The sealed position of the employee's latest capture since {@code since} (impossible travel check). */
    public Optional<Object[]> latestSealedPosition(UUID employmentId, Instant since) {
        return db.jdbc().sql("""
                        select coalesce(client_captured_at, captured_at) as at, geo_enc, key_version, person_id
                          from att.punch_capture
                         where tenant_id = :t and employment_id = :e and geo_enc is not null and outcome <> 'REJECTED'
                           and captured_at >= :s
                         order by captured_at desc limit 1""")
                .param("t", tenant()).param("e", employmentId).param("s", utc(since))
                .query((rs, n) -> new Object[] {instant(rs, "at"), rs.getBytes(2), rs.getInt(3),
                        rs.getObject(4, UUID.class)})
                .optional();
    }

    /** The sealed values of a capture: geo, ip, key version, person. */
    public Optional<Object[]> sealed(UUID captureId) {
        return db.jdbc().sql("""
                        select geo_enc, ip_enc, key_version, person_id from att.punch_capture
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", captureId)
                .query((rs, n) -> new Object[] {rs.getBytes(1), rs.getBytes(2), integer(rs, "key_version"),
                        rs.getObject(4, UUID.class)})
                .optional();
    }

    public boolean decide(UUID captureId, String status, String note) {
        return db.jdbc().sql("""
                        update att.punch_capture set review_status = :st, reviewed_at = now(), reviewed_by = :by,
                               review_note = :n
                         where tenant_id = :t and id = :id and review_status = 'PENDING'""")
                .param("t", tenant()).param("id", captureId).param("st", status).param("n", note)
                .param("by", actor()).update() == 1;
    }

    // =================================================================================================== selfies

    public void insertSelfie(UUID id, UUID captureId, UUID personId, String contentType, int size, byte[] photoEnc,
            int keyVersion, BigDecimal livenessScore, Boolean livenessPassed, LocalDate retainUntil) {
        db.jdbc().sql("""
                        insert into att.punch_selfie (tenant_id, id, capture_id, person_id, content_type, byte_size,
                               photo_enc, key_version, liveness_score, liveness_passed, retain_until)
                        values (:t, :id, :c, :p, :ct, :sz, :ph, :kv, :ls, :lp, :ru)""")
                .param("t", tenant()).param("id", id).param("c", captureId).param("p", personId)
                .param("ct", contentType).param("sz", size).param("ph", photoEnc).param("kv", keyVersion)
                .param("ls", livenessScore).param("lp", livenessPassed).param("ru", retainUntil).update();
    }

    /** {content type, sealed photo (null once purged), key version, person, liveness passed}. */
    public Optional<Object[]> selfie(UUID selfieId) {
        return db.jdbc().sql("""
                        select content_type, photo_enc, key_version, person_id, liveness_passed from att.punch_selfie
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", selfieId)
                .query((rs, n) -> new Object[] {rs.getString(1), rs.getBytes(2), rs.getInt(3),
                        rs.getObject(4, UUID.class), bool(rs, "liveness_passed")})
                .optional();
    }

    // ================================================================================================ retention

    /** Purges the sealed position / IP of captures past their date; the count. */
    public int purgeCaptures(LocalDate today, int limit) {
        return db.jdbc().sql("""
                        update att.punch_capture set geo_enc = null, ip_enc = null, purged_at = now()
                         where tenant_id = :t and (tenant_id, id) in (
                               select tenant_id, id from att.punch_capture
                                where tenant_id = :t and purged_at is null and purge_after < :d limit :l)""")
                .param("t", tenant()).param("d", today).param("l", limit).update();
    }

    // ===================================================================================== data subject (DSR)

    /** Every capture of a person (any employment), oldest first. */
    public List<CaptureRow> capturesOfPerson(UUID personId) {
        return db.jdbc().sql(CAPTURE_COLUMNS + " where c.tenant_id = :t and c.person_id = :p order by c.captured_at, c.id")
                .param("t", tenant()).param("p", personId).query(CaptureStore::capture).list();
    }

    /** {content type, byte size, liveness passed, retain until, purged} of the person's selfies by capture id. */
    public Map<UUID, Object[]> selfiesOfPerson(UUID personId) {
        Map<UUID, Object[]> out = new LinkedHashMap<>();
        db.jdbc().sql("""
                        select capture_id, content_type, byte_size, liveness_passed, retain_until, purged_at is not null
                          from att.punch_selfie where tenant_id = :t and person_id = :p""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), new Object[] {rs.getString(2), rs.getInt(3),
                        bool(rs, "liveness_passed"), rs.getObject(5, LocalDate.class), rs.getBoolean(6)}))
                .list();
        return out;
    }

    /** Purges the sealed position / IP of every capture of the person; the count. */
    public int purgeCapturesOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        update att.punch_capture set geo_enc = null, ip_enc = null, purged_at = now()
                         where tenant_id = :t and person_id = :p and purged_at is null""")
                .param("t", tenant()).param("p", personId).update();
    }

    /** Purges every selfie photo of the person; the count. */
    public int purgeSelfiesOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        update att.punch_selfie set photo_enc = null, purged_at = now()
                         where tenant_id = :t and person_id = :p and purged_at is null""")
                .param("t", tenant()).param("p", personId).update();
    }

    /** Purges selfie photos past their retention; the count. */
    public int purgeSelfies(LocalDate today, int limit) {
        return db.jdbc().sql("""
                        update att.punch_selfie set photo_enc = null, purged_at = now()
                         where tenant_id = :t and (tenant_id, id) in (
                               select tenant_id, id from att.punch_selfie
                                where tenant_id = :t and purged_at is null and retain_until < :d limit :l)""")
                .param("t", tenant()).param("d", today).param("l", limit).update();
    }
}
