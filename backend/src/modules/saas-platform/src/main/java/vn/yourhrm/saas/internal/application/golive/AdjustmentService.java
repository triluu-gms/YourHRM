package vn.yourhrm.saas.internal.application.golive;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.api.OpeningBalanceAdjustmentApproved;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.infra.SaasOutbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore.Plan;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceAdjustments;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Audited adjustment batches of locked opening balances (BR-SAAS-088, US-SAAS-068): once the first regular run of the
 * legal entity is approved, opening-balance imports are refused and a real error is corrected by a batch with a reason
 * and lines (ledger, employee, month, code, delta). Someone other than the requester approves it (DB CHECK
 * {@code golive_adjustment_batch_four_eyes_ck}); approval publishes {@code saas.OpeningBalanceAdjustmentApproved} (a
 * pointer) and the owner module of each ledger applies the lines as its own adjustment input, then marks the ledger
 * applied. Every change is row-audited. Ledger {@code YTD} (Payroll, {@code pay.ytd_balance} ADJUSTMENT rows) is
 * supported; SI history, leave and loans are refused for now (T&amp;A and Payroll already offer audited manual
 * adjustments of those).
 */
@Service
public class AdjustmentService implements OpeningBalanceAdjustments {

    static final List<String> SUPPORTED = List.of("YTD");

    public record LineRequest(String ledger, String employeeNo, LocalDate month, String code, BigDecimal delta,
            String note) {
    }

    public record BatchRequest(String reason, List<LineRequest> lines) {
    }

    public record DecisionRequest(Boolean approve, String note) {
    }

    public record BatchView(UUID id, String batchNo, UUID legalEntityId, String reason, String status,
            UUID requestedBy, Instant submittedAt, UUID decidedBy, Instant decidedAt, String decisionNote,
            List<String> appliedLedgers, Instant appliedAt, Instant createdAt, List<GoLiveStore.Line> lines) {
    }

    private final GoLiveStore store;
    private final GoLiveService plans;
    private final SaasOutbox outbox;

    AdjustmentService(GoLiveStore store, GoLiveService plans, SaasOutbox outbox) {
        this.store = store;
        this.plans = plans;
        this.outbox = outbox;
    }

    @SaasTransactional(readOnly = true)
    public List<BatchView> list(UUID planId) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_VIEW, false);
        return store.batches(p.id()).stream().map(b -> view(b, false)).toList();
    }

    @SaasTransactional(readOnly = true)
    public BatchView get(UUID planId, UUID batchId) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_VIEW, false);
        return view(batch(p, batchId, false), true);
    }

    @SaasTransactional
    public BatchView create(UUID planId, BatchRequest r) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_UPDATE, true);
        if (!p.locked()) {
            throw ApiException.conflict("cutover-not-locked", "The opening balances of " + p.legalEntityCode()
                    + " are still open: correct them by loading the template again");
        }
        String reason = r == null || r.reason() == null || r.reason().isBlank() ? null : r.reason().strip();
        if (reason == null) {
            throw ApiException.unprocessable("reason-required", "An adjustment batch needs a reason");
        }
        if (r.lines() == null || r.lines().isEmpty()) {
            throw ApiException.unprocessable("lines-required", "An adjustment batch needs at least one line");
        }
        List<GoLiveStore.Line> lines = new ArrayList<>();
        for (LineRequest l : r.lines()) {
            lines.add(line(p, lines.size() + 1, l));
        }
        UUID id = store.insertBatch(p.id(), p.legalEntityId(), reason);
        lines.forEach(l -> store.insertLine(id, l));
        return view(store.batch(id, false).orElseThrow(), true);
    }

    @SaasTransactional
    public BatchView submit(UUID planId, UUID batchId) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_UPDATE, false);
        GoLiveStore.Batch b = batch(p, batchId, true);
        if (!"DRAFT".equals(b.status())) {
            throw ApiException.conflict("batch-not-draft", "The batch is " + b.status());
        }
        store.submitBatch(batchId);
        return view(store.batch(batchId, false).orElseThrow(), true);
    }

    /** The second person's decision: APPROVED publishes the event for the owner modules, or REJECTED. */
    @SaasTransactional
    public BatchView decide(UUID planId, UUID batchId, DecisionRequest r) {
        Plan p = plans.visible(planId, SaasPermissions.GOLIVE_ADJUSTMENT_APPROVE, false);
        GoLiveStore.Batch b = batch(p, batchId, true);
        if (!"SUBMITTED".equals(b.status())) {
            throw ApiException.conflict("batch-not-submitted", "The batch is " + b.status());
        }
        if (b.requestedBy().equals(TenantContext.current().userAccountId())) {
            throw ApiException.conflict("four-eyes", "The requester of an adjustment batch cannot decide it");
        }
        boolean approve = r != null && Boolean.TRUE.equals(r.approve());
        String note = r == null || r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if (!approve && note == null) {
            throw ApiException.unprocessable("note-required", "A rejection needs a note");
        }
        try {
            store.decideBatch(batchId, approve ? "APPROVED" : "REJECTED", note);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("four-eyes", "The requester of an adjustment batch cannot decide it");
        }
        if (approve) {
            List<String> ledgers = store.lines(batchId).stream().map(GoLiveStore.Line::ledger).distinct().sorted()
                    .toList();
            LocalDate earliest = store.lines(batchId).stream().map(GoLiveStore.Line::month).min(LocalDate::compareTo)
                    .orElse(p.goLiveMonth());
            outbox.publish(new OpeningBalanceAdjustmentApproved(TenantContext.current().tenantId(), p.legalEntityId(),
                    batchId, b.batchNo(), ledgers, earliest));
        }
        return view(store.batch(batchId, false).orElseThrow(), true);
    }

    // ------------------------------------------------------------------------------------------- SPI

    @Override
    @SaasTransactional(readOnly = true)
    public Optional<OpeningBalanceAdjustments.Batch> approved(UUID batchId) {
        return store.batch(batchId, false).filter(b -> "APPROVED".equals(b.status()) || "APPLIED".equals(b.status()))
                .map(b -> new OpeningBalanceAdjustments.Batch(b.id(), b.batchNo(), b.legalEntityId(), b.reason(),
                        b.status(), store.lines(b.id()).stream().map(l -> new OpeningBalanceAdjustments.Line(
                                l.lineNo(), l.ledger(), l.employeeNo(), l.month(), l.code(), l.delta())).toList()));
    }

    @Override
    @SaasTransactional
    public void markApplied(UUID batchId, String ledger) {
        GoLiveStore.Batch b = store.batch(batchId, true)
                .orElseThrow(() -> ApiException.notFound("Adjustment batch", batchId));
        List<String> all = store.lines(b.id()).stream().map(GoLiveStore.Line::ledger).distinct().toList();
        store.markApplied(batchId, ledger, all);
    }

    // --------------------------------------------------------------------------------------- helpers

    private GoLiveStore.Batch batch(Plan p, UUID batchId, boolean forUpdate) {
        return store.batch(batchId, forUpdate).filter(b -> b.cutoverId().equals(p.id()))
                .orElseThrow(() -> ApiException.notFound("Adjustment batch", batchId));
    }

    private static GoLiveStore.Line line(Plan p, int no, LineRequest l) {
        String ledger = l.ledger() == null ? "" : l.ledger().strip().toUpperCase(Locale.ROOT);
        if (!SUPPORTED.contains(ledger)) {
            throw ApiException.unprocessable("ledger-not-supported", "Line " + no + ": ledger " + l.ledger()
                    + " is not adjustable through a batch yet (supported: " + SUPPORTED + ")");
        }
        if (l.employeeNo() == null || l.employeeNo().isBlank()) {
            throw ApiException.unprocessable("employee-required", "Line " + no
                    + ": the employee number is required");
        }
        String code = l.code() == null ? "" : l.code().strip().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            throw ApiException.unprocessable("invalid-code", "Line " + no + ": '" + l.code()
                    + "' is not a code");
        }
        if (l.month() == null || l.month().getDayOfMonth() != 1 || !l.month().isBefore(p.goLiveMonth())
                || l.month().isBefore(p.taxYearStart())) {
            throw ApiException.unprocessable("invalid-month", "Line " + no + ": the month is the first day of a"
                    + " month of the tax year before the go-live month " + p.goLiveMonth());
        }
        if (l.delta() == null || l.delta().signum() == 0) {
            throw ApiException.unprocessable("invalid-delta", "Line " + no
                    + ": the change is a non-zero amount");
        }
        return new GoLiveStore.Line(no, ledger, l.employeeNo().strip(), l.month(), code, l.delta(),
                l.note() == null || l.note().isBlank() ? null : l.note().strip());
    }

    private BatchView view(GoLiveStore.Batch b, boolean withLines) {
        return new BatchView(b.id(), b.batchNo(), b.legalEntityId(), b.reason(), b.status(), b.requestedBy(),
                b.submittedAt(), b.decidedBy(), b.decidedAt(), b.decisionNote(), b.appliedLedgers(), b.appliedAt(),
                b.createdAt(), withLines ? store.lines(b.id()) : List.of());
    }
}
