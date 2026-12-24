package vn.yourhrm.attendance.internal.application.overtime;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.application.notify.OvertimeConsentNotifier;
import vn.yourhrm.attendance.internal.application.policy.OtAgreementService;
import vn.yourhrm.attendance.internal.application.policy.PolicyResolver;
import vn.yourhrm.attendance.internal.application.timesheet.ActualOvertimeSink;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules.Piece;
import vn.yourhrm.attendance.internal.domain.overtime.OtDetectionRules.Span;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.OtDetection;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.NewRequest;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.Placement;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.RequestRow;

/**
 * Overtime detected from punches (BR-ATT-043, Dev3 ta-p2). Daily processing pushes the presence outside the shift of a
 * changed day; under an OT_DETECTION policy set in CONFIRM or AUTO mode (BR-ATT-083) the part no request covers becomes
 * DETECTED overtime requests:
 * <ul>
 *   <li>CONFIRM: a DRAFT without consent per counted piece; the employee is asked to confirm in ESS (consent + submit
 *       to the manager's approval) and the manager / HR may record the consent and submit it as any draft;</li>
 *   <li>AUTO: the first {@code autoApproveMaxMin} counted minutes of the day are approved at once when every legal check
 *       passes ({@link OvertimeService#autoApprove}), the rest is a DRAFT as in CONFIRM. Only on a work date covered
 *       by a collective overtime agreement of the legal entity ({@link OtAgreementService}, D-ta-dev3-04); without one
 *       AUTO acts as CONFIRM.</li>
 * </ul>
 * Drafts the detection made and nobody touched yet (no consent) are re-derived on each recalculation: unchanged
 * pieces are kept, others cancelled. Requests in approval, approved ones and drafts with consent count as covering.
 * Without a policy set, or in PRE_APPROVAL mode, nothing is detected (phase-1 behaviour). Paid minutes stay
 * min(approved, actual) through {@link OvertimeResults}.
 */
@Component
@Order(100) // before OvertimeResults (unordered): its recordActual then pays the requests approved here
public class OvertimeDetection implements ActualOvertimeSink {

    private static final Set<String> OPEN = Set.of("DRAFT", "PENDING", "APPROVED");

    private final OvertimeStore store;
    private final PolicyResolver policies;
    private final OvertimeService service;
    private final OvertimeConsentNotifier consentNotifier;
    private final OtAgreementService agreements; // Dev3 ta-p2-r2 (D-ta-dev3-04)

    public OvertimeDetection(OvertimeStore store, PolicyResolver policies, OvertimeService service,
            OvertimeConsentNotifier consentNotifier, OtAgreementService agreements) {
        this.agreements = agreements;
        this.store = store;
        this.policies = policies;
        this.service = service;
        this.consentNotifier = consentNotifier;
    }

    @Override
    @AttTransactional
    public void recordActual(UUID employmentId, LocalDate workDate, List<Interval> actualOt) {
        Placement where = store.placement(employmentId, workDate).orElse(null);
        if (where == null || store.frozen(where.legalEntityId(), workDate)) {
            return;
        }
        var resolved = policies.otDetection(employmentId, workDate).orElse(null);
        List<RequestRow> open = store.requestsOfDay(employmentId, workDate, OPEN);
        List<RequestRow> managed = open.stream().filter(OvertimeDetection::managed).toList();
        if (resolved == null || "PRE_APPROVAL".equals(resolved.rules().mode())) {
            managed.forEach(r -> store.decide(r.id(), "CANCELLED", null));
            return;
        }
        OtDetection p = resolved.rules();
        List<Span> covered = open.stream().filter(r -> !managed(r))
                .map(r -> new Span(r.plannedStartAt(), r.plannedEndAt())).toList();
        List<Span> actual = actualOt.stream().map(i -> new Span(i.start(), i.end())).toList();
        List<Span> uncovered = OtDetectionRules.uncovered(actual, covered);
        int autoDone = open.stream().filter(r -> "APPROVED".equals(r.status()) && "DETECTED".equals(r.source())
                && OvertimeService.AUTO_DETECTED.equals(r.consentMethod())).mapToInt(RequestRow::plannedMinutes).sum();
        // Dev3 ta-p2-r2 (D-ta-dev3-04): without a collective overtime agreement in force on the work date, AUTO acts
        // as CONFIRM (the employee's consent is asked for every piece)
        boolean auto = "AUTO".equals(p.mode()) && agreements.inForce(where.legalEntityId(), workDate).isPresent();
        // end Dev3 ta-p2-r2
        Integer autoLeft = auto ? Math.max(0, p.autoApproveMaxMin() - autoDone) : null;
        List<Piece> pieces = OtDetectionRules.pieces(uncovered, p.minBlockMin(), p.roundingMin(), autoLeft);

        // keep the untouched drafts that still match a piece, cancel the others
        Set<UUID> kept = new HashSet<>();
        List<Piece> toCreate = new ArrayList<>();
        for (Piece piece : pieces) {
            RequestRow match = piece.auto() ? null : managed.stream()
                    .filter(r -> !kept.contains(r.id()) && r.plannedStartAt().equals(piece.start())
                            && r.plannedEndAt().equals(piece.end()))
                    .findFirst().orElse(null);
            if (match != null) {
                kept.add(match.id());
            } else {
                toCreate.add(piece);
            }
        }
        managed.stream().filter(r -> !kept.contains(r.id())).forEach(r -> store.decide(r.id(), "CANCELLED", null));

        int autoMin = 0;
        int pendingConfirm = managed.stream().filter(r -> kept.contains(r.id())).mapToInt(RequestRow::plannedMinutes)
                .sum();
        for (Piece piece : toCreate) {
            UUID id = store.insertRequest(new NewRequest(employmentId, where.legalEntityId(), where.orgUnitId(), null,
                    workDate, piece.start(), piece.end(), piece.minutes(), "Làm thêm giờ phát hiện từ dữ liệu chấm công",
                    false, null), "DETECTED", "PAY");
            boolean done = piece.auto() && service.autoApprove(id);
            if (done) {
                autoMin += piece.minutes();
            } else {
                pendingConfirm += piece.minutes();
                consentNotifier.consentRequested(employmentId, id, workDate);
            }
        }
        int counted = pieces.stream().mapToInt(Piece::minutes).sum();
        store.upsertDetection(employmentId, where.legalEntityId(), workDate, resolved.setId(), p.mode(),
                OtDetectionRules.total(uncovered), counted, autoMin + autoDone, pendingConfirm);
    }

    /** A DETECTED draft nobody has acted on yet: the detection may replace it. */
    private static boolean managed(RequestRow r) {
        return "DETECTED".equals(r.source()) && "DRAFT".equals(r.status()) && !r.employeeConsent();
    }
}
