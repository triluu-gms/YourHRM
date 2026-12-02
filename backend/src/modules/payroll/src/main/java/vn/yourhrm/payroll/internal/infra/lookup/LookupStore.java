package vn.yourhrm.payroll.internal.infra.lookup;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRow;
import vn.yourhrm.payroll.internal.domain.lookup.LookupTableDef;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.expression.YflType;

/**
 * SQL of {@code pay.lookup_table}, {@code pay.lookup_table_version} and {@code pay.lookup_row} (US-PAY-004). Runs inside
 * the caller's Payroll transaction; tenant rows only. Published versions and their rows are frozen by the database
 * ({@code tg_lookup_version_guard}, {@code tg_lookup_row_guard}); every write is row-audited (BR-PAY-121).
 */
@Component
public class LookupStore {

    public record TableRow(UUID id, LookupTableDef def, String status, int version) {
    }

    public record VersionRow(UUID id, UUID tableId, int versionNo, EffectivePeriod period, String status,
            int rowCount, String rowsSha256, Instant publishedAt, UUID publishedBy, int version) {
    }

    /** A PUBLISHED version with its table and rows, for the run snapshot. */
    public record PublishedVersion(TableRow table, VersionRow version, List<LookupRow> rows) {
    }

    private final PayDb db;

    public LookupStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ tables

    private static final String TABLE_COLUMNS = """
            select id, code, name, name_en, kind, key_types, value_type, status, version from pay.lookup_table""";

    public List<TableRow> tables(String status) {
        return db.jdbc().sql(TABLE_COLUMNS + " " + """
                         where tenant_id = :t and (cast(:st as text) is null or status = :st)
                         order by code""")
                .param("t", tenant()).param("st", status).query(LookupStore::table).list();
    }

    public Optional<TableRow> table(UUID id) {
        return db.jdbc().sql(TABLE_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(LookupStore::table).optional();
    }

    public Optional<TableRow> lockTable(UUID id) {
        return db.jdbc().sql(TABLE_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(LookupStore::table).optional();
    }

    /** Tables by code (the formula catalog). */
    public List<TableRow> tablesByCode(Collection<String> codes) {
        if (codes.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(TABLE_COLUMNS + " where tenant_id = :t and code in (:codes) order by code")
                .param("t", tenant()).param("codes", codes).query(LookupStore::table).list();
    }

    /** The codes of the tenant's pay scales (LOOKUP reads them by grade and step code, P6-03). */
    public List<String> payScaleCodes() {
        return db.jdbc().sql("select code from pay.pay_scale where tenant_id = :t and status <> 'INACTIVE' order by code")
                .param("t", tenant()).query(String.class).list();
    }

    /** Whether a pay scale already uses {@code code} (one namespace for LOOKUP, decision P6-03). */
    public boolean payScaleCodeTaken(String code) {
        return db.jdbc().sql("select exists (select 1 from pay.pay_scale where tenant_id = :t and code = :c)")
                .param("t", tenant()).param("c", code).query(Boolean.class).single();
    }

    public UUID insertTable(LookupTableDef d) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.lookup_table (tenant_id, id, code, name, name_en, kind, key_types,
                                   value_type, created_by, updated_by)
                            values (:t, :id, :code, :vi, :en, :kind, cast(:keys as text[]), :vt, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", d.code()).param("vi", d.nameVi())
                    .param("en", d.nameEn()).param("kind", d.kind().name()).param("keys", keyTypes(d))
                    .param("vt", d.valueType().name()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("lookup_table_code_uq")) {
                throw ApiException.conflict("table-code-taken", "A lookup table with code " + d.code()
                        + " already exists");
            }
            throw e;
        }
        return id;
    }

    /** Names, status and (while nothing is published) kind and types. @return false when stale */
    public boolean updateTable(UUID id, LookupTableDef d, String status, int version) {
        return db.jdbc().sql("""
                        update pay.lookup_table
                           set name = :vi, name_en = :en, kind = :kind, key_types = cast(:keys as text[]),
                               value_type = :vt, status = :st, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("vi", d.nameVi()).param("en", d.nameEn()).param("kind", d.kind().name())
                .param("keys", keyTypes(d)).param("vt", d.valueType().name()).param("st", status)
                .param("by", actor()).param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static String keyTypes(LookupTableDef d) {
        return "{" + String.join(",", d.keyTypes().stream().map(Enum::name).toList()) + "}";
    }

    private static TableRow table(ResultSet rs, int n) throws SQLException {
        Array arr = rs.getArray("key_types");
        List<YflType> keys = arr == null ? List.of()
                : Arrays.stream((String[]) arr.getArray()).map(YflType::valueOf).toList();
        LookupTableDef def = new LookupTableDef(rs.getString("code"), rs.getString("name"), rs.getString("name_en"),
                LookupTableDef.Kind.valueOf(rs.getString("kind")), keys, YflType.valueOf(rs.getString("value_type")));
        return new TableRow(rs.getObject("id", UUID.class), def, rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ versions

    private static final String VERSION_COLUMNS = """
            select id, lookup_table_id, version_no, valid_from, valid_to, status, row_count, rows_sha256,
                   published_at, published_by, version
              from pay.lookup_table_version""";

    public List<VersionRow> versions(UUID tableId) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and lookup_table_id = :tb order by valid_from, version_no""")
                .param("t", tenant()).param("tb", tableId).query(LookupStore::version).list();
    }

    public Optional<VersionRow> version(UUID tableId, UUID versionId) {
        return db.jdbc().sql(VERSION_COLUMNS + " where tenant_id = :t and lookup_table_id = :tb and id = :id")
                .param("t", tenant()).param("tb", tableId).param("id", versionId).query(LookupStore::version)
                .optional();
    }

    public UUID insertVersion(UUID tableId, EffectivePeriod period) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.lookup_table_version (tenant_id, id, lookup_table_id, version_no, valid_from,
                               valid_to, created_by, updated_by)
                        values (:t, :id, :tb,
                                (select coalesce(max(version_no), 0) + 1 from pay.lookup_table_version
                                  where tenant_id = :t and lookup_table_id = :tb),
                                :from, :to, :by, :by)""")
                .param("t", tenant()).param("id", id).param("tb", tableId).param("from", period.validFrom())
                .param("to", period.validTo()).param("by", actor()).update();
        return id;
    }

    /** The dates of a DRAFT. @return false when stale */
    public boolean updateDraftPeriod(UUID versionId, EffectivePeriod period, int version) {
        return db.jdbc().sql("""
                        update pay.lookup_table_version
                           set valid_from = :from, valid_to = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("from", period.validFrom()).param("to", period.validTo()).param("by", actor())
                .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    /** Replaces the rows of a DRAFT and bumps its version. @return false when stale */
    public boolean replaceRows(UUID versionId, LookupTableDef def, List<LookupRow> rows, int version) {
        int touched = db.jdbc().sql("""
                        update pay.lookup_table_version
                           set row_count = :n, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("n", rows.size()).param("by", actor()).param("t", tenant()).param("id", versionId)
                .param("v", version).update();
        if (touched != 1) {
            return false;
        }
        db.jdbc().sql("delete from pay.lookup_row where tenant_id = :t and table_version_id = :id")
                .param("t", tenant()).param("id", versionId).update();
        insertRows(versionId, def, rows);
        return true;
    }

    /** Copies the rows of {@code fromVersion} into the DRAFT {@code toVersion} (a new version starts as a copy). */
    public void copyRows(UUID fromVersion, UUID toVersion) {
        db.jdbc().sql("""
                        insert into pay.lookup_row (tenant_id, id, table_version_id, row_no, key1, key2, key3,
                               value_num, value_text, value_bool, band_from, band_to, band_rate, band_fixed,
                               created_by)
                        select tenant_id, sys.uuid_v7(), :to, row_no, key1, key2, key3, value_num, value_text,
                               value_bool, band_from, band_to, band_rate, band_fixed, :by
                          from pay.lookup_row where tenant_id = :t and table_version_id = :from""")
                .param("to", toVersion).param("by", actor()).param("t", tenant()).param("from", fromVersion).update();
        db.jdbc().sql("""
                        update pay.lookup_table_version
                           set row_count = (select count(*) from pay.lookup_row
                                             where tenant_id = :t and table_version_id = :to)
                         where tenant_id = :t and id = :to""")
                .param("t", tenant()).param("to", toVersion).update();
    }

    private void insertRows(UUID versionId, LookupTableDef def, List<LookupRow> rows) {
        for (LookupRow r : rows) {
            Band b = r.band();
            db.jdbc().sql("""
                            insert into pay.lookup_row (tenant_id, id, table_version_id, row_no, key1, key2, key3,
                                   value_num, value_text, value_bool, band_from, band_to, band_rate, band_fixed,
                                   created_by)
                            values (:t, :id, :v, :no, :k1, :k2, :k3, :num, :txt, :bool, :bf, :bt, :br, :bx, :by)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("v", versionId).param("no", r.rowNo())
                    .param("k1", key(r, 0)).param("k2", key(r, 1)).param("k3", key(r, 2))
                    .param("num", r.value() instanceof BigDecimal d ? d : null)
                    .param("txt", r.value() instanceof String s ? s : null)
                    .param("bool", r.value() instanceof Boolean x ? x : null)
                    .param("bf", b == null ? null : b.from()).param("bt", b == null ? null : b.to())
                    .param("br", b == null ? null : b.rate()).param("bx", b == null ? null : b.fixed())
                    .param("by", actor()).update();
        }
    }

    private static String key(LookupRow r, int i) {
        return i < r.keys().size() ? r.keys().get(i) : null;
    }

    public boolean deleteDraft(UUID versionId, int version) {
        return db.jdbc().sql("""
                        delete from pay.lookup_table_version
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    /** DRAFT to PUBLISHED with the frozen hash and row count. @return false when stale */
    public boolean publish(UUID versionId, String rowsSha256, int rowCount, int version) {
        try {
            return db.jdbc().sql("""
                            update pay.lookup_table_version
                               set status = 'PUBLISHED', rows_sha256 = :sha, row_count = :n, published_at = now(),
                                   published_by = :by, updated_by = :by, version = version + 1
                             where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                    .param("sha", rowsSha256).param("n", rowCount).param("by", actor()).param("t", tenant())
                    .param("id", versionId).param("v", version).update() == 1;
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("lookup_table_version_period_ex")) {
                throw ApiException.conflict("lookup-version-overlap",
                        "The dates overlap another PUBLISHED version of this table");
            }
            throw e;
        }
    }

    public void endVersion(UUID versionId, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.lookup_table_version set valid_to = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PUBLISHED'""")
                .param("to", validTo).param("by", actor()).param("t", tenant()).param("id", versionId).update();
    }

    public boolean retire(UUID versionId, int version) {
        return db.jdbc().sql("""
                        update pay.lookup_table_version set status = 'RETIRED', updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PUBLISHED' and version = :v""")
                .param("by", actor()).param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    private static VersionRow version(ResultSet rs, int n) throws SQLException {
        OffsetDateTime published = rs.getObject("published_at", OffsetDateTime.class);
        return new VersionRow(rs.getObject("id", UUID.class), rs.getObject("lookup_table_id", UUID.class),
                rs.getInt("version_no"), new EffectivePeriod(rs.getObject("valid_from", LocalDate.class),
                        rs.getObject("valid_to", LocalDate.class)), rs.getString("status"), rs.getInt("row_count"),
                rs.getString("rows_sha256"), published == null ? null : published.toInstant(),
                rs.getObject("published_by", UUID.class), rs.getInt("version"));
    }

    // ============================================================================================ rows

    public List<LookupRow> rows(UUID versionId) {
        return db.jdbc().sql("""
                        select row_no, key1, key2, key3, value_num, value_text, value_bool, band_from, band_to,
                               band_rate, band_fixed
                          from pay.lookup_row where tenant_id = :t and table_version_id = :v order by row_no""")
                .param("t", tenant()).param("v", versionId).query(LookupStore::row).list();
    }

    private static LookupRow row(ResultSet rs, int n) throws SQLException {
        BigDecimal from = rs.getBigDecimal("band_from");
        if (from != null) {
            return new LookupRow(rs.getInt("row_no"), List.of(), null, new Band(exact(from),
                    exact(rs.getBigDecimal("band_to")), exact(rs.getBigDecimal("band_rate")),
                    exact(rs.getBigDecimal("band_fixed"))));
        }
        List<String> keys = new ArrayList<>();
        for (String k : new String[] {rs.getString("key1"), rs.getString("key2"), rs.getString("key3")}) {
            if (k != null) {
                keys.add(k);
            }
        }
        Object value = rs.getBigDecimal("value_num") != null ? exact(rs.getBigDecimal("value_num"))
                : rs.getString("value_text") != null ? rs.getString("value_text")
                        : (Object) rs.getObject("value_bool", Boolean.class);
        return new LookupRow(rs.getInt("row_no"), keys, value, null);
    }

    /** numeric(28,10) back to the value as entered (no trailing zeros, never a negative scale). */
    static BigDecimal exact(BigDecimal d) {
        if (d == null) {
            return null;
        }
        BigDecimal s = d.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    // ============================================================================================ snapshot

    /**
     * The PUBLISHED versions of the tables {@code codes} that overlap {@code period}, with their rows: what a payroll
     * run freezes in its config snapshot (BR-PAY-072).
     */
    public List<PublishedVersion> publishedOverlapping(Collection<String> codes, EffectivePeriod period) {
        List<TableRow> tables = tablesByCode(codes);
        List<PublishedVersion> out = new ArrayList<>();
        for (TableRow t : tables) {
            List<VersionRow> versions = db.jdbc().sql(VERSION_COLUMNS + " " + """
                             where tenant_id = :t and lookup_table_id = :tb and status = 'PUBLISHED'
                               and valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                             order by valid_from""")
                    .param("t", tenant()).param("tb", t.id()).param("from", period.validFrom())
                    .param("to", period.validTo()).query(LookupStore::version).list();
            for (VersionRow v : versions) {
                out.add(new PublishedVersion(t, v, rows(v.id())));
            }
        }
        return out;
    }
}
