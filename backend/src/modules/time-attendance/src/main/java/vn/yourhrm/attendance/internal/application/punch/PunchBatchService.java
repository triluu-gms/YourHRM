package vn.yourhrm.attendance.internal.application.punch;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.BatchRow;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.BatchSpan;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.FrozenPeriod;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.VoidRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Punch import batches and their void (BR-ATT-025, US-ATT-020; review 2026-12-07 Q13 default proposal). A batch is the
 * set of raw punches one Core import job stored. Voiding it never changes a raw punch (BR-ATT-027): it records the job
 * in {@code att.punch_import_void}, and every punch of a voided job is left out of daily processing, the quarantine,
 * the close checklist and the punch reads (the R-03 punch log shows them as VOIDED). The days of the employments with
 * matched punches in the batch are then recomputed after commit ({@link PunchesMatched}).
 *
 * <ul>
 *   <li>A reason is required; the void is audited ({@code VOID punch_import_batch}) and row-audited.</li>
 *   <li>Refused (409 {@code period-closed}) while a day of a matched punch, or the day before it (night shifts), lies
 *       in a CLOSED or LOCKED attendance period of its legal entity: reopen the period first.</li>
 *   <li>{@code att.punch.void} must cover every punch of the batch (matched legal entity / org unit / employment, else
 *       the device's legal entity and location); a batch with punches of unregistered terminals needs a tenant-wide
 *       scope.</li>
 *   <li>A void is final. The corrected file is imported again: punches that only the voided batch stored are stored
 *       again under a key salted with the new job ({@code PunchParsing.reimported}).</li>
 *   <li>Known limit: a punch is stored once, by the first batch that had it. Voiding that batch also drops the punch
 *       when a later batch repeated it; import the later file again to restore it.</li>
 * </ul>
 */
@Service
public class PunchBatchService {

    /** Longest date range of one batch list call (partition pruning on the monthly partitions). */
    static final int MAX_RANGE_DAYS = 92;

    public record BatchView(UUID importJobId, Instant receivedAt, long punchCount, long validCount,
            long quarantinedCount, long ignoredCount, long employmentCount, LocalDate firstDate, LocalDate lastDate,
            boolean voided, String voidReason, Instant voidedAt, UUID voidedBy) {

        static BatchView of(BatchRow b) {
            VoidRow v = b.voided();
            return new BatchView(b.importJobId(), b.receivedAt(), b.punchCount(), b.validCount(), b.quarantinedCount(),
                    b.ignoredCount(), b.employmentCount(), b.firstDate(), b.lastDate(), v != null,
                    v == null ? null : v.reason(), v == null ? null : v.voidedAt(), v == null ? null : v.voidedBy());
        }
    }

    /** The void and the days recomputed after commit (per employment, hint − 1 .. hint + 1). */
    public record VoidResult(BatchView batch, int employmentsRecomputed, LocalDate recomputeFrom,
            LocalDate recomputeTo) {
    }

    private final PunchStore store;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final ApplicationEventPublisher events;

    public PunchBatchService(PunchStore store, AuthorizationService authz, AuditLog audit, BusinessClock clock,
            ApplicationEventPublisher events) {
        this.store = store;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
        this.events = events;
    }

    /** Batches with punches dated in {@code [from, to]}, newest first, counted over the punches in the caller's scope. */
    @AttTransactional(readOnly = true)
    public List<BatchView> list(LocalDate from, LocalDate to, UUID importJobId, int limit, int offset) {
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) {
            throw ApiException.unprocessable("invalid-range", "Give from <= to, at most " + MAX_RANGE_DAYS
                    + " days apart");
        }
        return store.batches(from, to, importJobId, authz.scopeFor(AttendancePermissions.PUNCH_VIEW, clock.today()),
                Math.clamp(limit, 1, 500), Math.max(0, offset)).stream().map(BatchView::of).toList();
    }

    /** One batch with its totals over every punch; 404 when no punch of it is in the caller's scope. */
    @AttTransactional(readOnly = true)
    public BatchView get(UUID importJobId) {
        BatchRow b = store.batch(importJobId).orElseThrow(() -> ApiException.notFound("Punch import batch",
                importJobId));
        ScopePredicate scope = authz.scopeFor(AttendancePermissions.PUNCH_VIEW, clock.today());
        boolean visible = store.batchPlacements(importJobId).stream()
                .anyMatch(p -> scope.covers(p[0], p[1], p[2], p[3]));
        if (!visible) {
            throw ApiException.notFound("Punch import batch", importJobId);
        }
        return BatchView.of(b);
    }

    /** Voids the batch (see the class comment). */
    @AttTransactional
    public VoidResult voidBatch(UUID importJobId, String reason) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to void an import batch");
        }
        if (why.length() > 1000) {
            throw ApiException.unprocessable("reason-too-long", "The reason is at most 1000 characters");
        }
        BatchRow batch = store.batch(importJobId).orElseThrow(() -> ApiException.notFound("Punch import batch",
                importJobId));
        ScopePredicate scope = authz.scopeFor(AttendancePermissions.PUNCH_VOID, clock.today());
        for (UUID[] p : store.batchPlacements(importJobId)) {
            if (!scope.covers(p[0], p[1], p[2], p[3])) {
                throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "batch-not-in-scope",
                        p[0] == null ? "The batch holds punches of unregistered terminals: only a tenant-wide scope"
                                + " can void it" : "Some punches of the batch are outside your data scope");
            }
        }
        if (batch.voided() != null) {
            throw ApiException.conflict("batch-already-voided", "The import batch was voided on "
                    + batch.voided().voidedAt());
        }
        List<FrozenPeriod> frozen = store.frozenPeriodsOfBatch(importJobId);
        if (!frozen.isEmpty()) {
            throw ApiException.conflict("period-closed", "Punches of the batch fall in attendance period(s) "
                    + frozen.stream().map(f -> f.periodStart() + ".." + f.periodEnd() + " (" + f.status() + ")")
                            .distinct().collect(Collectors.joining(", "))
                    + "; reopen the period before voiding the batch");
        }
        if (!store.insertVoid(importJobId, why, batch)) {
            throw ApiException.conflict("batch-already-voided", "The import batch was voided meanwhile");
        }
        List<BatchSpan> spans = store.batchSpans(importJobId);
        Map<String, String> details = new LinkedHashMap<>();
        details.put("reason", why);
        details.put("punches", String.valueOf(batch.punchCount()));
        details.put("employments", String.valueOf(spans.size()));
        details.put("from", String.valueOf(batch.firstDate()));
        details.put("to", String.valueOf(batch.lastDate()));
        audit.record(new BusinessAction("VOID", "att", "punch_import_batch", importJobId, null, details));

        Map<UUID, LocalDate[]> ranges = new LinkedHashMap<>();
        spans.forEach(s -> ranges.put(s.employmentId(), new LocalDate[] {s.firstDate(), s.lastDate()}));
        if (!ranges.isEmpty()) {
            // daily processing recomputes these days (hint − 1 .. hint + 1) after commit (BR-ATT-038)
            events.publishEvent(new PunchesMatched(TenantContext.current().tenantId(), ranges));
        }
        LocalDate from = spans.stream().map(BatchSpan::firstDate).min(LocalDate::compareTo).orElse(null);
        LocalDate to = spans.stream().map(BatchSpan::lastDate).max(LocalDate::compareTo).orElse(null);
        BatchView view = BatchView.of(store.batch(importJobId).orElseThrow());
        return new VoidResult(view, spans.size(), from == null ? null : from.minusDays(1),
                to == null ? null : to.plusDays(1));
    }
}
