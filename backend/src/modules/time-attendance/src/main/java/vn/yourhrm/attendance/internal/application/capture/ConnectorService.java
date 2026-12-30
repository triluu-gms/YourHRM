package vn.yourhrm.attendance.internal.application.capture;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Batch;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Item;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.attendance.internal.domain.capture.ClockDrift;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.DevicePunch;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.Parsed;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.BatchReceipt;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.ConnectorDevice;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.ConnectorState;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Online device connector (BR-ATT-021, NFR-ATT-004, BR-ATT-026): turning a registered device into an online one
 * (connector type + vendor adapter + clock correction), the agent's heartbeat (clock, buffer state, version) and the
 * entry points that turn a vendor payload or a JSON batch into a {@link Batch} for {@link PunchIntakeService}.
 *
 * <p>Authentication of the agent: the agent signs in as a technical account holding {@code att.device.ingest} in the
 * device's scope. // TA-INTEGRATE: SaaS API clients (saas/p2-integration, BR-SAAS-056): accept an API-client
 * credential with a {@code punches:write} scope bound to the device instead of a technical user account.
 */
@Service
public class ConnectorService {

    static final Set<String> CONNECTOR_TYPES = Set.of("FILE_IMPORT", "AGENT_PUSH", "AGENT_PULL", "DIRECT_PUSH");

    public record ConnectorInput(String connectorType, String adapterCode, Boolean applyClockCorrection) {
    }

    public record ConnectorView(UUID deviceId, String code, String terminalCode, UUID legalEntityId, UUID locationId,
            String timeZone, String connectorType, String adapterCode, boolean applyClockCorrection, String status,
            int version, ConnectorState state, boolean clockDrifted, List<BatchReceipt> recentBatches) {
    }

    /** What the agent learns from a heartbeat: server time and the limits it must respect. */
    public record HeartbeatAck(Instant serverTime, Integer clockOffsetSec, boolean clockDrift, long maxBackfillDays,
            int maxBatchSize, long mergeWindowSeconds, Double maxPunchesPerSecond) {
    }

    /** A punch of a JSON batch (GENERIC_JSON adapter). */
    public record JsonPunch(String enrolId, LocalDateTime time, String direction, String verifyMethod) {
    }

    private final CaptureStore store;
    private final PunchIntakeService intake;
    private final Settings settings;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;
    // Dev2 ta-p2-r2 (D-ta-dev2-07): per-tenant limit of the connector path, own configuration, shared limiter
    private final TenantRateLimiter limiter;
    private final TenantRateLimiter.Limit connectorLimit;
    // P2C Dev3: JSON vendor payloads (Hikvision ISAPI)
    private final tools.jackson.databind.json.JsonMapper json;

    public ConnectorService(CaptureStore store, PunchIntakeService intake, Settings settings,
            AuthorizationService authz, AuditLog audit, BusinessClock clock, TenantRateLimiter limiter,
            tools.jackson.databind.json.JsonMapper json,
            @org.springframework.beans.factory.annotation.Value(
                    "${yhrm.attendance.connector.punches-per-second:50}") double connectorRate,
            @org.springframework.beans.factory.annotation.Value(
                    "${yhrm.attendance.connector.burst-seconds:10}") double connectorBurst) {
        this.store = store;
        this.intake = intake;
        this.settings = settings;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
        this.limiter = limiter;
        this.json = json;
        this.connectorLimit = new TenantRateLimiter.Limit(CONNECTOR_KIND, connectorRate, connectorBurst);
    }

    /** Bucket kind of the connector in {@link TenantRateLimiter}. */
    public static final String CONNECTOR_KIND = "connector";

    /**
     * D-ta-dev2-07 (NFR-ATT-001 / 010): the punches of a connector batch count against the tenant's connector rate.
     * A batch bigger than the burst could never pass, so it is a 422 (the heartbeat tells the agent the size).
     */
    private void throttle(int punches) {
        TenantRateLimiter.Limit l = limiter.effective(connectorLimit);
        if (!l.unlimited() && punches > l.capacity()) {
            throw ApiException.unprocessable("batch-exceeds-rate-limit", "A connector batch holds at most "
                    + (long) l.capacity() + " punches at the tenant's rate limit; split it");
        }
        limiter.take(connectorLimit, Math.max(1, punches));
    }

    private int maxBatchSize() {
        TenantRateLimiter.Limit l = limiter.effective(connectorLimit);
        return l.unlimited() ? PunchIntakeService.MAX_ITEMS
                : (int) Math.max(1, Math.min(PunchIntakeService.MAX_ITEMS, Math.floor(l.capacity())));
    }
    // end Dev2 ta-p2-r2

    // ===================================================================================== administration

    @AttTransactional(readOnly = true)
    public ConnectorView view(UUID deviceId) {
        return view(visible(deviceId, AttendancePermissions.DEVICE_VIEW));
    }

    @AttTransactional(readOnly = true)
    public List<ConnectorView> list() {
        return store.onlineDevices(authz.scopeFor(AttendancePermissions.DEVICE_VIEW, clock.today())).stream()
                .map(this::view).toList();
    }

    /** Sets the connector of a registered device (BR-ATT-021); FILE_IMPORT turns it back into a file-only device. */
    @AttTransactional
    public ConnectorView configure(UUID deviceId, int version, ConnectorInput in) {
        ConnectorDevice d = visible(deviceId, AttendancePermissions.DEVICE_UPDATE);
        String type = in.connectorType() == null ? null : in.connectorType().strip().toUpperCase(Locale.ROOT);
        if (type == null || !CONNECTOR_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-connector-type", "The connector type is one of "
                    + CONNECTOR_TYPES);
        }
        String adapter = in.adapterCode() == null ? null : in.adapterCode().strip().toUpperCase(Locale.ROOT);
        if ("FILE_IMPORT".equals(type)) {
            adapter = null;
        } else if (adapter == null || !DevicePayloads.ADAPTERS.contains(adapter)) {
            throw ApiException.unprocessable("invalid-adapter", "The adapter is one of " + DevicePayloads.ADAPTERS);
        }
        boolean correction = Boolean.TRUE.equals(in.applyClockCorrection());
        if (!store.setConnector(deviceId, version, type, adapter, correction)) {
            throw ApiException.conflict("stale-version", "The device was changed by someone else; reload it");
        }
        audit.record(new BusinessAction("CONFIGURE_CONNECTOR", "att", "device", deviceId, d.legalEntityId(),
                Map.of("connectorType", type, "adapter", String.valueOf(adapter), "clockCorrection",
                        String.valueOf(correction))));
        return view(store.device(deviceId).orElseThrow());
    }

    private ConnectorView view(ConnectorDevice d) {
        ConnectorState s = store.state(d.id()).orElse(null);
        long threshold = settings.longValue(CaptureCatalogues.CLOCK_DRIFT_MINUTES,
                new Settings.Scope(d.legalEntityId(), null), clock.today());
        boolean drifted = s != null && s.clockOffsetSec() != null && ClockDrift.drifted(s.clockOffsetSec(), threshold);
        return new ConnectorView(d.id(), d.code(), d.terminalCode(), d.legalEntityId(), d.locationId(), d.timeZone(),
                d.connectorType(), d.adapterCode(), d.applyClockCorrection(), d.status(), d.version(), s, drifted,
                store.batchesOfDevice(d.id(), 20));
    }

    private ConnectorDevice visible(UUID id, String permission) {
        ConnectorDevice d = store.device(id).orElseThrow(() -> ApiException.notFound("Device", id));
        if (!authz.scopeFor(permission, clock.today()).covers(d.legalEntityId(), null, d.locationId(), null)) {
            throw ApiException.notFound("Device", id);
        }
        return d;
    }

    // ========================================================================================= agent side

    /** The online device {@code code} the caller may push for (404 when unknown or outside the scope). */
    private ConnectorDevice agentDevice(String code) {
        ConnectorDevice d = store.deviceByCode(code).orElseThrow(() -> ApiException.notFound("Device", code));
        if (!authz.scopeFor(AttendancePermissions.DEVICE_INGEST, clock.today()).covers(d.legalEntityId(), null,
                d.locationId(), null)) {
            throw ApiException.notFound("Device", code);
        }
        if (!d.online()) {
            throw ApiException.conflict("device-not-online", "The device has no online connector");
        }
        return d;
    }

    /** NFR-ATT-004: the agent reports its clock and buffer; the answer carries the server time and the limits. */
    @AttTransactional
    public HeartbeatAck heartbeat(String deviceCode, LocalDateTime deviceClock, String agentVersion, Integer buffered,
            Instant oldestBuffered) {
        return heartbeat(agentDevice(deviceCode), deviceClock, agentVersion, buffered, oldestBuffered);
    }

    /** P2C Dev3: the heartbeat of a device already authenticated (agent credential, {@link AgentApiService}). */
    @AttTransactional
    public HeartbeatAck heartbeat(ConnectorDevice d, LocalDateTime deviceClock, String agentVersion, Integer buffered,
            Instant oldestBuffered) {
        Instant now = Instant.now();
        Integer offset = deviceClock == null ? null
                : ClockDrift.offsetSeconds(deviceClock.atZone(PunchIntakeService.zone(d.timeZone())).toInstant(), now);
        store.heartbeat(d.id(), offset, agentVersion == null ? null : agentVersion.strip(),
                buffered == null ? null : Math.max(0, buffered), oldestBuffered);
        Settings.Scope scope = new Settings.Scope(d.legalEntityId(), null);
        long threshold = settings.longValue(CaptureCatalogues.CLOCK_DRIFT_MINUTES, scope, clock.today());
        return new HeartbeatAck(now, offset, offset != null && ClockDrift.drifted(offset, threshold),
                Math.max(7, settings.longValue(CaptureCatalogues.MAX_BACKFILL_DAYS, scope, clock.today())),
                maxBatchSize(),
                settings.longValue(CaptureCatalogues.MERGE_WINDOW_SECONDS, scope, clock.today()),
                limiter.effective(connectorLimit).unlimited() ? null : limiter.effective(connectorLimit).perSecond());
    }

    /** A JSON batch of the device's agent (GENERIC_JSON / FAKE adapters, or any agent that splits the fields). */
    @AttTransactional
    public Receipt pushJson(String deviceCode, String batchId, LocalDateTime deviceClock, List<JsonPunch> items) {
        return pushJson(agentDevice(deviceCode), null, batchId, deviceClock, items);
    }

    /**
     * P2C Dev3: a JSON batch of a device; {@code bound} is the device's own scope when a device credential
     * authenticated the call (null = the caller's {@code att.device.ingest} scope).
     */
    @AttTransactional
    public Receipt pushJson(ConnectorDevice d, ScopePredicate bound, String batchId, LocalDateTime deviceClock,
            List<JsonPunch> items) {
        List<Item> list = items == null ? List.of() : items.stream()
                .map(p -> new Item(null, p.enrolId(), null, p.time(), p.direction(), p.verifyMethod())).toList();
        throttle(list.size());
        return intake.ingest(new Batch(PunchIntakeService.SOURCE_DEVICE, d, batchId, DevicePayloads.GENERIC_JSON,
                null, deviceClock, list, List.of()), bound);
    }

    /**
     * A vendor payload as the terminal sends it (ZKTeco ADMS ATTLOG text, FAKE lines), parsed by the device's own
     * adapter. Without a batch id the payload's hash is the batch key, so a re-sent payload is a replay.
     */
    @AttTransactional
    public Receipt pushPayload(String deviceCode, String batchId, LocalDateTime deviceClock, byte[] body) {
        return pushPayload(agentDevice(deviceCode), null, batchId, deviceClock, body);
    }

    /** P2C Dev3: a vendor payload of a device; {@code bound} as in {@link #pushJson(ConnectorDevice, ScopePredicate,
     * String, LocalDateTime, List)}. */
    @AttTransactional
    public Receipt pushPayload(ConnectorDevice d, ScopePredicate bound, String batchId, LocalDateTime deviceClock,
            byte[] body) {
        String adapter = d.adapterCode();
        if (DevicePayloads.GENERIC_JSON.equals(adapter)) {
            throw new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "adapter-expects-json",
                    "This device's adapter takes JSON batches (POST .../batches)");
        }
        if (body == null || body.length == 0) {
            throw ApiException.unprocessable("empty-payload", "The payload is empty");
        }
        if (body.length > 2_000_000) {
            throw ApiException.unprocessable("payload-too-large", "A payload is at most 2 MB");
        }
        Parsed parsed = parse(d, adapter, body);
        return ingestParsed(d, bound, adapter, batchId, deviceClock, body, parsed);
    }

    /** P2C Dev3: the vendor payload, text lines or JSON events, parsed by the device's adapter. */
    Parsed parse(ConnectorDevice d, String adapter, byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        if (!DevicePayloads.JSON_PAYLOAD_ADAPTERS.contains(adapter)) {
            return DevicePayloads.parseText(adapter, text);
        }
        return DevicePayloads.parseJsonEvents(adapter, readJson(text));
    }

    /** A JSON document, or JSON lines (one event per line) as some terminals stream them. */
    private Object readJson(String text) {
        try {
            return json.readValue(text, Object.class);
        } catch (RuntimeException whole) {
            List<Object> lines = new java.util.ArrayList<>();
            for (String line : text.split("\\r?\\n")) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    lines.add(json.readValue(line, Object.class));
                } catch (RuntimeException e) {
                    throw ApiException.unprocessable("invalid-json-payload",
                            "The payload is neither a JSON document nor JSON lines");
                }
            }
            return lines;
        }
    }

    /** Ingests a parsed payload; without a batch id the payload's hash is the batch key. */
    Receipt ingestParsed(ConnectorDevice d, ScopePredicate bound, String adapter, String batchId,
            LocalDateTime deviceClock, byte[] body, Parsed parsed) {
        String key = batchId != null && !batchId.isBlank() ? batchId.strip()
                : DevicePayloads.payloadKey(d.code(), body);
        List<Item> items = parsed.punches().stream().map(ConnectorService::item).toList();
        throttle(items.size());
        return intake.ingest(new Batch(PunchIntakeService.SOURCE_DEVICE, d, key, adapter, null, deviceClock, items,
                parsed.errors()), bound);
    }

    private static Item item(DevicePunch p) {
        return new Item(null, p.enrolId(), null, p.localTime(), p.direction(), p.verifyMethod());
    }

    static ZoneId zoneOf(ConnectorDevice d) {
        return PunchIntakeService.zone(d.timeZone());
    }
}
