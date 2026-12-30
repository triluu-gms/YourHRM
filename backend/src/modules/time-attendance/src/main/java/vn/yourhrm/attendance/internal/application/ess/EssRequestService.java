package vn.yourhrm.attendance.internal.application.ess;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.CreateCommand;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.Finding;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.Outcome;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.RequestView;
import vn.yourhrm.attendance.internal.application.timesheet.CorrectionService;
import vn.yourhrm.attendance.internal.application.timesheet.CorrectionService.RequestInput;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.timesheet.TimesheetStore.CorrectionRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Requests an employee files in self-service (BRD review 2026-12-07 §3.3, Q5 default: R2-06): a correction of their
 * own attendance day (BR-ATT-036) and their own overtime (BR-ATT-040). "Me" is resolved as on the ESS read pages (the
 * SELF scope of {@code att.ess.view}); the work itself is done by {@link CorrectionService} and {@link OvertimeService}
 * with the same checks as the HR path, so the employee's SELF-scoped {@code att.timesheet_correction.request},
 * {@code att.overtime.request} and {@code att.overtime.consent} are checked there again.
 *
 * <p>Correction attachments (BR-ATT-036, review 2026-12-07 §3.3) are uploaded before the request as correction evidence
 * of the employment ({@code POST /core/documents}, type {@code ATT_CORRECTION_EVIDENCE}) and cited in
 * {@code attachmentDocumentIds}: they are kept on the correction ({@code attachment_document_ids}), so the HR and
 * payroll views show them. The ESS page also attaches the files to the request's Core workflow instance once it exists
 * ({@code POST /core/workflow/instances/{id}/attachments}, BR-CORE-054), where the approver sees them.
 */
@Service
public class EssRequestService {

    /** Self-registered overtime; times are local, an end not after the start is on the next day. */
    public record MyOvertimeInput(UUID employmentId, LocalDate workDate, LocalTime startTime, LocalTime endTime,
            String reason) {
    }

    private final AttendanceEssService ess;
    private final CorrectionService corrections;
    private final OvertimeService overtime;

    public EssRequestService(AttendanceEssService ess, CorrectionService corrections, OvertimeService overtime) {
        this.ess = ess;
        this.corrections = corrections;
        this.overtime = overtime;
    }

    /** The codes I may ask for in a correction (work, business trip, WFH), labelled in {@code lang}. */
    @AttTransactional(readOnly = true)
    public List<AttendanceEssService.Label> requestableCodes(String lang) {
        String l = EssLabels.lang(lang);
        return corrections.requestableCodes().stream()
                .map(c -> new AttendanceEssService.Label(c.code(), EssLabels.pick(c.labelVi(), c.labelEn(), l)))
                .toList();
    }

    /** A correction request of one of my days, approved through Core's workflow {@code att.ATT_CORRECTION}. */
    @AttTransactional
    public CorrectionRow requestCorrection(UUID employmentId, RequestInput in) {
        return corrections.request(ess.employment(employmentId), in);
    }

    /** My overtime requests whose work date is in the range (DRAFT ones waiting for my consent included). */
    @AttTransactional(readOnly = true)
    public List<RequestView> overtimeRequests(UUID employmentId, LocalDate from, LocalDate to) {
        return overtime.listOf(ess.employment(employmentId), from, to);
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-05): what the caps would say about my detected overtime before I confirm it
    @AttTransactional(readOnly = true)
    public List<OvertimeService.CapWarnings> overtimeCapWarnings(UUID employmentId, LocalDate from, LocalDate to) {
        return overtime.capWarningsOf(ess.employment(employmentId), from, to);
    }
    // end Dev3 ta-p2-r2

    /**
     * Self-registered overtime: my consent is the request itself (method ESS) and it is submitted at once, through the
     * same checks as the HR path (schedule, overlap, protected worker, daily limit, the monthly / annual caps per legal
     * entity counting approved + pending minutes, the 300-hour notice). A blocking finding refuses the request (422
     * with the findings) and nothing is kept; warnings are returned with the submitted request. An employee can never
     * override a cap.
     */
    @AttTransactional
    public Outcome registerOvertime(MyOvertimeInput in) {
        UUID e = ess.employment(in.employmentId());
        Outcome o = overtime.create(new CreateCommand(List.of(e), in.workDate(), in.startTime(), in.endTime(),
                in.reason(), true, "ESS", true, null)).getFirst();
        if (!o.submitted()) {
            Finding first = o.findings().stream().filter(f -> "BLOCK".equals(f.severity())).findFirst()
                    .orElse(new Finding("overtime-not-submitted", "BLOCK", "The request could not be submitted",
                            Map.of()));
            throw ApiException.unprocessable(first.code(), first.message(), Map.of("findings", o.findings()));
        }
        return o;
    }

    /** My consent to overtime a manager planned, then the submit (see {@link OvertimeService#consentAndSubmit}). */
    @AttTransactional
    public Outcome consent(UUID requestId) {
        return overtime.consentAndSubmit(requestId);
    }

    @AttTransactional
    public RequestView decline(UUID requestId, String reason) {
        return overtime.decline(requestId, reason);
    }

    // Dev3 ta-p2 (BR-ATT-050): my TOIL balance and my compensation choice

    /** My TOIL balance (lots, minutes and days available) on {@code asOf}. */
    @AttTransactional(readOnly = true)
    public vn.yourhrm.attendance.internal.application.toil.ToilService.BalanceView myToil(
            vn.yourhrm.attendance.internal.application.toil.ToilService toil, UUID employmentId, LocalDate asOf) {
        return toil.balanceOf(ess.employment(employmentId), asOf);
    }
    // end Dev3 ta-p2
}
