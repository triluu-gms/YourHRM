package vn.yourhrm.people.internal.web.assignment;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.assignment.AssignmentService;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.AssignmentView;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeRequest;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeResult;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.LineTerms;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.LineView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Dev1 ppl-p2: concurrent positions (kiêm nhiệm, BR-PPL-033) and secondments (biệt phái, BR-PPL-034) as separate
 * assignment lines of an employment. Both go through the reason's approval (CONCURRENT_POSITION / SECONDMENT, Core
 * process {@code hr.JOB_CHANGE}) and issue a decision; the PRIMARY line stays the employee's main assignment.
 */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people/employments/{employmentId}")
class AssignmentLineController {

    private final AssignmentService assignments;

    AssignmentLineController(AssignmentService assignments) {
        this.assignments = assignments;
    }

    /** {@code assignmentKey} = change an existing concurrent line from {@code effectiveDate}; null = a new line. */
    record ConcurrentBody(@NotNull LocalDate effectiveDate, LocalDate endDate, UUID assignmentKey,
            @NotNull @Valid AssignmentController.AttributesRequest attributes,
            @Size(max = 64) String allowanceComponentCode, @DecimalMin("0") BigDecimal allowanceAmount,
            @Size(max = 200) String signatoryName, @Size(max = 200) String signatoryTitle,
            @Size(max = 2000) String comment) {
    }

    record SecondmentBody(@NotNull LocalDate effectiveDate, @NotNull LocalDate endDate,
            @NotNull UUID hostLegalEntityId, UUID payingLegalEntityId, Boolean costRecharge,
            @NotNull @Valid AssignmentController.AttributesRequest attributes,
            @Size(max = 200) String signatoryName, @Size(max = 200) String signatoryTitle,
            @Size(max = 2000) String comment) {
    }

    record EndBody(@NotNull LocalDate lastDay, @NotBlank @Size(max = 1000) String reason) {
    }

    record AllowanceBody(@Size(max = 64) String componentCode, @DecimalMin("0") BigDecimal amount) {
    }

    @PostMapping("/assignments/concurrent")
    @RequiresPermission(PeoplePermissions.ASSIGNMENT_UPDATE)
    public ChangeResult concurrent(@PathVariable UUID employmentId, @Valid @RequestBody ConcurrentBody b) {
        return assignments.requestChange(employmentId, new ChangeRequest("CONCURRENT_POSITION", b.effectiveDate(),
                        b.endDate(), b.attributes().toAttributes(), null, null, null, b.signatoryName(),
                        b.signatoryTitle(), b.comment()),
                new LineTerms(b.assignmentKey(), null, null, false, b.allowanceComponentCode(), b.allowanceAmount()));
    }

    @PostMapping("/assignments/secondments")
    @RequiresPermission(PeoplePermissions.ASSIGNMENT_UPDATE)
    public ChangeResult secondment(@PathVariable UUID employmentId, @Valid @RequestBody SecondmentBody b) {
        return assignments.requestChange(employmentId, new ChangeRequest("SECONDMENT", b.effectiveDate(),
                        b.endDate(), b.attributes().toAttributes(), null, null, null, b.signatoryName(),
                        b.signatoryTitle(), b.comment()),
                new LineTerms(null, b.hostLegalEntityId(), b.payingLegalEntityId(),
                        Boolean.TRUE.equals(b.costRecharge()), null, null));
    }

    @GetMapping("/assignment-lines")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<LineView> lines(@PathVariable UUID employmentId) {
        return assignments.lines(employmentId);
    }

    @PostMapping("/assignment-lines/{assignmentKey}/end")
    @RequiresPermission(PeoplePermissions.ASSIGNMENT_UPDATE)
    public AssignmentView end(@PathVariable UUID employmentId, @PathVariable UUID assignmentKey,
            @Valid @RequestBody EndBody b) {
        return assignments.endLine(employmentId, assignmentKey, b.lastDay(), b.reason());
    }

    @PutMapping("/assignment-lines/{assignmentKey}/allowance")
    @RequiresPermission(PeoplePermissions.COMPENSATION_UPDATE)
    public LineView allowance(@PathVariable UUID employmentId, @PathVariable UUID assignmentKey,
            @Valid @RequestBody AllowanceBody b) {
        return assignments.updateAllowance(employmentId, assignmentKey, b.componentCode(), b.amount());
    }
}
