package vn.yourhrm.attendance.internal.application.capture;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.DeviceClockDriftDetected;
import vn.yourhrm.attendance.internal.domain.capture.ClockDrift;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge;
import vn.yourhrm.attendance.internal.domain.capture.PunchMerge.Kept;
import vn.yourhrm.attendance.internal.domain.punch.PunchMatching;
import vn.yourhrm.attendance.internal.domain.punch.PunchMatching.Decision;
import vn.yourhrm.attendance.internal.domain.punch.PunchMatching.Span;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing.Normalised;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.BatchReceipt;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.ConnectorDevice;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.NewBatch;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.OnlinePunch;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.EmploymentDates;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.Placement;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Ingestion of punch batches from online connectors and the public API (BR-ATT-021 / 085, BR-ATT-026, NFR-ATT-001 /
 * 004): one T&amp;A transaction per batch.
 *
 * <ol>
 * <li>Idempotent by batch: a batch key already received returns the first receipt ({@code replay}); punches are also
 * deduplicated one by one by their identity (terminal, enrol id, device time), across files, connectors and API, so a
 * buffer re-sent under another batch key stores nothing twice.</li>
 * <li>Each punch is read in the device's zone; with clock correction on, its UTC time is moved by the measured offset
 * (the device's wall clock stays as evidence). Too old (beyond {@code att.connector_max_backfill_days}, at least the 7
 * days of NFR-ATT-004), in the future or in a month without a partition: refused, counted, reported per item.</li>
 * <li>Matching through the enrolment mapping like an import (unknown / expired → quarantine), or directly by
 * employment for the API. A matched punch within the merge window of a VALID punch of the same employee becomes
 * MERGED into it (BR-ATT-026).</li>
 * <li>The receipt, the clock state and a drift alert (event + notification, once a day) are written in the same
 * transaction; the days are recomputed after commit through {@link CaptureRecomputeQueue}.</li>
 * </ol>
 */
@Service
public class PunchIntakeService {

    public static final String SOURCE_DEVICE = "DEVICE";
    public static final String SOURCE_API = "API";
    static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final int MAX_ITEMS = 5000;
    private static final Duration FUTURE_TOLERANCE = Duration.ofMinutes(5);

    /**
     * One punch to ingest: either {@code terminalCode} / {@code enrolId} (matched through the enrolment mapping) or
     * {@code employmentId} (API: the external system knows the employment).
     */
    public record Item(String terminalCode, String enrolId, UUID employmentId, LocalDateTime localTime,
            String direction, String verifyMethod) {
    }

    /**
     * @param device       the sending device (connector), null for the public API
     * @param batchKey     the sender's batch id (stable when re-sent)
     * @param deviceClock  the device's wall clock when the batch was sent (clock drift), null if unknown
     * @param parseErrors  lines the adapter could not read (counted as rejected)
     */
    public record Batch(String source, ConnectorDevice device, String batchKey, String adapterCode, String clientRef,
            LocalDateTime deviceClock, List<Item> items, List<DevicePayloads.LineError> parseErrors) {
    }

    public record ItemError(int index, String code) {
    }

    public record Receipt(UUID batchId, boolean replay, int items, int inserted, int duplicates, int merged,
            int quarantined, int rejected, Integer clockOffsetSec, boolean clockDrift, List<ItemError> errors,
            Instant receivedAt) {

        static Receipt of(BatchReceipt r) {
            return new Receipt(r.id(), true, r.itemCount(), r.insertedCount(), r.duplicateCount(), r.mergedCount(),
                    r.quarantinedCount(), r.rejectedCount(), r.clockOffsetSec(), false, List.of(), r.receivedAt());
        }
    }

    private final CaptureStore store;
    private final PunchStore punches;
    private final Settings settings;
    private final AuthorizationService authz;
    private final AttOutbox outbox;
    private final CaptureNotifications notifications;
    private final CaptureRecomputeQueue recompute;
    private final BusinessClock clock;

    public PunchIntakeService(CaptureStore store, PunchStore punches, Settings settings, AuthorizationService authz,
            AttOutbox outbox, CaptureNotifications notifications, CaptureRecomputeQueue recompute,
            BusinessClock clock) {
        this.store = store;
        this.punches = punches;
        this.settings = settings;
        this.authz = authz;
        this.outbox = outbox;
        this.notifications = notifications;
        this.recompute = recompute;
        this.clock = clock;
    }

    /** Per-batch caches. */
    private final class Context {
        final LocalDate today = clock.today();
        final Instant now = Instant.now();
        final ScopePredicate scope;

        Context(ScopePredicate bound) {
            scope = bound != null ? bound : authz.scopeFor(AttendancePermissions.DEVICE_INGEST, today);
        }

        final List<LocalDate[]> partitions = store.punchPartitions();
        final Map<String, Optional<ConnectorDevice>> devices = new HashMap<>();
        final Map<String, List<Span>> spans = new HashMap<>();
        final Map<String, Optional<Placement>> placements = new HashMap<>();
        final Map<UUID, Optional<EmploymentDates>> employments = new HashMap<>();
        final Map<String, List<Kept>> kept = new HashMap<>();
        final Map<UUID, Long> mergeWindow = new HashMap<>();
        final Map<UUID, Long> backfill = new HashMap<>();
        final Map<UUID, LocalDate[]> ranges = new LinkedHashMap<>();

        boolean partitionOpen(LocalDate d) {
            return partitions.stream().anyMatch(p -> !d.isBefore(p[0]) && d.isBefore(p[1]));
        }

        long setting(Map<UUID, Long> cache, String key, UUID le) {
            return cache.computeIfAbsent(le, k -> settings.longValue(key, new Settings.Scope(k, null), today));
        }

        Optional<Placement> placement(UUID employment, LocalDate d) {
            return placements.computeIfAbsent(employment + "|" + d, k -> punches.placement(employment, d));
        }
    }

    @AttTransactional
    public Receipt ingest(Batch batch) {
        return ingest(batch, null);
    }

    /**
     * P2C Dev3 (NFR-ATT-010): {@code bound} replaces the caller's {@code att.device.ingest} scope when the batch was
     * authenticated by a device credential of the agent API (no user): the device's own legal entity / location.
     */
    @AttTransactional
    public Receipt ingest(Batch batch, ScopePredicate bound) {
        if (batch.batchKey() == null || batch.batchKey().isBlank() || batch.batchKey().length() > 128) {
            throw ApiException.unprocessable("invalid-batch-key", "The batch id is 1-128 characters");
        }
        if (batch.items().size() > MAX_ITEMS) {
            throw ApiException.unprocessable("batch-too-large", "A batch holds at most " + MAX_ITEMS + " punches");
        }
        ConnectorDevice device = batch.device();
        Context ctx = new Context(bound);
        if (device != null) {
            requireScope(ctx.scope, device);
            if (!device.online() || !"ACTIVE".equals(device.status())) {
                throw ApiException.conflict("device-not-online",
                        "The device is not an active online device; set up its connector first");
            }
        }
        UUID deviceId = device == null ? null : device.id();
        Optional<BatchReceipt> seen = store.batch(deviceId, batch.batchKey());
        if (seen.isPresent()) {
            return Receipt.of(seen.get());
        }

        // --- clock (BR-ATT-026)
        Integer offset = null;
        boolean drift = false;
        if (device != null && batch.deviceClock() != null) {
            ZoneId zone = zone(device.timeZone());
            offset = ClockDrift.offsetSeconds(batch.deviceClock().atZone(zone).toInstant(), ctx.now);
            long threshold = settings.longValue(CaptureCatalogues.CLOCK_DRIFT_MINUTES,
                    new Settings.Scope(device.legalEntityId(), null), ctx.today);
            drift = ClockDrift.drifted(offset, threshold);
            if (drift) {
                store.batchReceived(device.id(), offset);
                if (store.markDriftAlert(device.id())) {
                    outbox.publish(new DeviceClockDriftDetected(TenantContext.current().tenantId(),
                            device.legalEntityId(), device.id(), device.code(), offset, threshold,
                            device.applyClockCorrection(), ctx.now));
                    notifications.clockDrift(device.id(), device.code(), device.legalEntityId(), device.locationId(),
                            offset);
                }
            }
        }
        Integer correction = device != null && device.applyClockCorrection() ? offset : null;

        UUID batchId = Ids.newId();
        int inserted = 0;
        int duplicates = 0;
        int merged = 0;
        int quarantined = 0;
        List<ItemError> errors = new ArrayList<>();
        batch.parseErrors().forEach(e -> errors.add(new ItemError(-e.line(), e.code())));
        Instant first = null;
        Instant last = null;
        for (int i = 0; i < batch.items().size(); i++) {
            Item it = batch.items().get(i);
            try {
                String status = store(ctx, batch, it, device, batchId, correction);
                switch (status) {
                    case "DUPLICATE" -> duplicates++;
                    case PunchMatching.VALID -> inserted++;
                    case "MERGED" -> {
                        inserted++;
                        merged++;
                    }
                    default -> {
                        inserted++;
                        quarantined++;
                    }
                }
                Instant at = it.localTime().atZone(zone(device, it, ctx)).toInstant();
                first = first == null || at.isBefore(first) ? at : first;
                last = last == null || at.isAfter(last) ? at : last;
            } catch (ApiException e) {
                errors.add(new ItemError(i, e.code()));
            }
        }
        int rejected = errors.size();
        if (!store.insertBatch(new NewBatch(batchId, deviceId, batch.batchKey(), batch.source(), batch.adapterCode(),
                batch.clientRef(), batch.deviceClock() == null || device == null ? null
                        : batch.deviceClock().atZone(zone(device.timeZone())).toInstant(),
                offset, batch.items().size() + batch.parseErrors().size(), inserted, duplicates, merged, quarantined,
                rejected, first, last))) {
            // the same batch was stored by a concurrent request: let the sender retry, it then gets that receipt
            throw ApiException.conflict("batch-in-progress", "The same batch is being stored; retry to get its receipt");
        }
        if (device != null && !drift) {
            store.batchReceived(device.id(), offset);
        }
        if (!ctx.ranges.isEmpty()) {
            UUID tenant = TenantContext.current().tenantId();
            Map<UUID, LocalDate[]> ranges = Map.copyOf(ctx.ranges);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        recompute.add(tenant, ranges);
                    }
                });
            } else {
                recompute.add(tenant, ranges);
            }
        }
        return new Receipt(batchId, false, batch.items().size() + batch.parseErrors().size(), inserted, duplicates,
                merged, quarantined, rejected, offset, drift, errors, ctx.now);
    }

    /** Stores one punch; its validation status, or DUPLICATE. Refusals are {@link ApiException}s with a code. */
    private String store(Context ctx, Batch batch, Item it, ConnectorDevice device, UUID batchId, Integer correction) {
        if (it.localTime() == null) {
            throw ApiException.unprocessable("invalid-time", "time");
        }
        String direction = it.direction() == null ? "UNKNOWN" : PunchParsing.direction(it.direction());
        if (direction == null) {
            throw ApiException.unprocessable("invalid-direction", "direction");
        }
        String verify = it.verifyMethod() == null ? null : PunchParsing.verifyMethod(it.verifyMethod());
        // the device of the punch: the sender, else (API) the registered terminal
        ConnectorDevice dev = device;
        String terminal;
        String enrol;
        if (it.employmentId() != null) {
            terminal = it.terminalCode() == null ? "API" : it.terminalCode().strip();
            enrol = "EMP:" + it.employmentId();
        } else {
            enrol = DevicePayloads.enrol(it.enrolId() == null ? "" : it.enrolId());
            if (dev == null) {
                if (it.terminalCode() == null || it.terminalCode().isBlank()) {
                    throw ApiException.unprocessable("terminal-required", "terminalCode");
                }
                dev = ctx.devices.computeIfAbsent(it.terminalCode().strip(), store::deviceByCode).orElse(null);
            }
            terminal = dev != null ? dev.terminalCode() : it.terminalCode().strip();
        }
        if (batch.device() == null && dev != null && !ctx.scope.covers(dev.legalEntityId(), null, dev.locationId(),
                null)) {
            throw ApiException.unprocessable("device-not-in-scope", "terminalCode");
        }
        ZoneId zone = zone(dev, it, ctx);
        Normalised n = PunchParsing.normalise(terminal, enrol, it.localTime(), zone);
        Instant at = correction == null ? n.punchAt() : ClockDrift.corrected(n.punchAt(), correction);
        if (at.isAfter(ctx.now.plus(FUTURE_TOLERANCE))) {
            throw ApiException.unprocessable("punch-in-future", "time");
        }
        if (!ctx.partitionOpen(n.workDateHint())) {
            throw ApiException.unprocessable("punch-month-not-open", "time");
        }

        // --- match
        UUID employment;
        UUID mapping = null;
        String status;
        if (it.employmentId() != null) {
            EmploymentDates e = ctx.employments.computeIfAbsent(it.employmentId(), punches::employment)
                    .orElseThrow(() -> ApiException.unprocessable("unknown-employment", "employmentId"));
            Placement pl = ctx.placement(e.employmentId(), n.workDateHint()).orElse(null);
            UUID le = pl == null ? e.legalEntityId() : pl.legalEntityId();
            if (!ctx.scope.covers(le, pl == null ? null : pl.orgUnitId(), pl == null ? null : pl.locationId(),
                    e.employmentId())) {
                throw ApiException.unprocessable("employment-not-in-scope", "employmentId");
            }
            employment = e.employmentId();
            status = PunchMatching.VALID;
        } else {
            if (dev == null && !ctx.scope.tenantWide()) {
                throw ApiException.unprocessable("unknown-terminal", "terminalCode");
            }
            Decision d = PunchMatching.decide(dev == null ? null : dev.id(), enrol,
                    ctx.spans.computeIfAbsent(enrol, punches::spansOfEnrol), n.workDateHint());
            employment = d.employmentId();
            mapping = d.mappingId();
            status = d.status();
        }
        Placement placement = employment == null ? null : ctx.placement(employment, n.workDateHint()).orElse(null);
        UUID le = placement != null ? placement.legalEntityId() : dev != null ? dev.legalEntityId() : null;
        if (le != null) {
            long days = Math.max(7, ctx.setting(ctx.backfill, CaptureCatalogues.MAX_BACKFILL_DAYS, le));
            if (n.workDateHint().isBefore(ctx.today.minusDays(days))) {
                throw ApiException.unprocessable("punch-too-old", "time");
            }
        }

        // --- merge (BR-ATT-026)
        UUID mergedInto = null;
        if (PunchMatching.VALID.equals(status) && le != null) {
            long window = ctx.setting(ctx.mergeWindow, CaptureCatalogues.MERGE_WINDOW_SECONDS, le);
            List<Kept> kept = ctx.kept.computeIfAbsent(employment + "|" + n.workDateHint(), k -> store
                    .validPunches(employment, n.workDateHint().minusDays(1), n.workDateHint().plusDays(1)).stream()
                    .map(r -> new Kept((UUID) r[0], (Instant) r[1])).collect(java.util.stream.Collectors
                            .toCollection(ArrayList::new)));
            Optional<Kept> into = PunchMerge.into(kept, at, Duration.ofSeconds(Math.max(0, window)));
            if (into.isPresent()) {
                mergedInto = into.get().id();
                status = "MERGED";
            }
        }
        Optional<UUID> id = store.insertPunch(new OnlinePunch(n, at, correction, batch.source(),
                dev == null ? null : dev.id(), terminal, enrol, direction, verify, batchId, null, employment,
                placement, mapping, status, mergedInto));
        if (id.isEmpty()) {
            return "DUPLICATE";
        }
        if (PunchMatching.VALID.equals(status)) {
            ctx.kept.computeIfAbsent(employment + "|" + n.workDateHint(), k -> new ArrayList<>())
                    .add(new Kept(id.get(), at));
            ctx.ranges.merge(employment, new LocalDate[] {n.workDateHint(), n.workDateHint()},
                    (a, b) -> new LocalDate[] {a[0].isBefore(b[0]) ? a[0] : b[0], a[1].isAfter(b[1]) ? a[1] : b[1]});
        }
        return status;
    }

    private static ZoneId zone(ConnectorDevice dev, Item it, Context ctx) {
        return dev == null ? DEFAULT_ZONE : zone(dev.timeZone());
    }

    static ZoneId zone(String id) {
        ZoneId z = PunchParsing.zone(id);
        return z == null ? DEFAULT_ZONE : z;
    }

    private static void requireScope(ScopePredicate scope, ConnectorDevice d) {
        if (!scope.covers(d.legalEntityId(), null, d.locationId(), null)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "device-not-in-scope",
                    "The device is outside the data scope of this connector account");
        }
    }
}
