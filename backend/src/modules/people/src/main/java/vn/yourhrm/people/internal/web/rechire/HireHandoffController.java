package vn.yourhrm.people.internal.web.rechire;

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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.assignment.AssignmentService;
import vn.yourhrm.people.internal.application.contract.ContractTerms;
import vn.yourhrm.people.internal.application.rechire.HireHandoffService;
import vn.yourhrm.people.internal.application.rechire.HireHandoffService.Accept;
import vn.yourhrm.people.internal.application.rechire.HireHandoffService.Accepted;
import vn.yourhrm.people.internal.application.rechire.HireHandoffService.Handoff;
import vn.yourhrm.people.api.SalaryEvents.Allowance;
import vn.yourhrm.people.internal.application.salary.SalaryService.SalaryTerms;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Recruitment hand-offs waiting for HR (P2C, BR-PPL-050..053): list, detail, accept (creates the pre-hire from the
 * offer and the pulled package, {@code people.HireHandoffProcessed} ACCEPTED), reject, and close the review flag set
 * by an amendment / withdrawal after processing.
 */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people/hire-handoffs")
class HireHandoffController {

    private final HireHandoffService handoffs;

    HireHandoffController(HireHandoffService handoffs) {
        this.handoffs = handoffs;
    }

    @GetMapping
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    List<Handoff> list(@RequestParam(required = false) String status) {
        return handoffs.list(status);
    }

    @GetMapping("/{hireId}")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    Handoff get(@PathVariable UUID hireId) {
        return handoffs.get(hireId);
    }

    record AssignmentBody(@NotNull UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId,
            UUID managerEmploymentId, UUID locationId, UUID costCentreId, BigDecimal fte) {
    }

    record ContractBody(@NotBlank String contractTypeCode, LocalDate startDate, LocalDate endDate,
            Integer probationDays, @Size(max = 64) String probationLevelCode, BigDecimal probationPayPct,
            UUID jobTitleId, @Size(max = 64) String definiteExceptionCode,
            @Size(max = 1000) String definiteExceptionNote) {
    }

    record AllowanceBody(@NotBlank @Size(max = 64) String componentCode, @NotNull @DecimalMin("0") BigDecimal amount,
            Boolean inSiSalary) {
    }

    record SalaryBody(String payBasis, String salaryKind,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal baseSalaryAmount,
            @DecimalMin("0") BigDecimal agreedNetAmount, List<@NotBlank String> netGuaranteedScope,
            @DecimalMin("0") BigDecimal siSalaryAmount, String currencyCode, @Size(max = 64) String payScaleCode,
            @Size(max = 64) String payScaleStepCode, BigDecimal probationPct, @Valid List<AllowanceBody> allowances) {
    }

    record AcceptBody(@Size(max = 64) String workerCategoryCode, @Size(max = 64) String employeeCategoryCode,
            @Size(max = 64) String workingRegimeCode, LocalDate hireDate, @Valid AssignmentBody assignment,
            @Valid ContractBody contract, @Valid SalaryBody salary, @Size(max = 16) String nationalIdType,
            @Size(max = 32) String nationalId, @Size(max = 32) String taxCode, @Size(max = 32) String siNumber,
            Boolean acknowledgeWarnings, @Size(max = 200) String signatoryName,
            @Size(max = 200) String signatoryTitle, @Size(max = 64) String genderCode,
            @Size(max = 2) String nationalityCode) {
    }

    @PostMapping("/{hireId}/accept")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    Accepted accept(@PathVariable UUID hireId, @Valid @RequestBody AcceptBody b) {
        AssignmentService.Attributes asg = b.assignment() == null ? null : new AssignmentService.Attributes(
                b.assignment().orgUnitId(), b.assignment().positionId(), b.assignment().jobTitleId(),
                b.assignment().gradeId(), b.assignment().managerEmploymentId(), b.assignment().locationId(),
                b.assignment().costCentreId(), null, b.assignment().fte());
        ContractBody c = b.contract();
        ContractTerms terms = c == null ? null : new ContractTerms(c.contractTypeCode(), c.startDate(), c.endDate(),
                c.probationDays(), b.signatoryName(), b.signatoryTitle(), c.probationLevelCode(), c.probationPayPct(),
                c.jobTitleId(), c.definiteExceptionCode(), c.definiteExceptionNote());
        SalaryBody s = b.salary();
        SalaryTerms salary = s == null ? null : new SalaryTerms(s.payBasis(), s.salaryKind(), s.baseSalaryAmount(),
                s.agreedNetAmount(), s.netGuaranteedScope(), s.siSalaryAmount(), s.currencyCode(), s.payScaleCode(),
                s.payScaleStepCode(), s.probationPct(), s.allowances() == null ? List.of()
                        : s.allowances().stream().map(a -> new Allowance(a.componentCode(), a.amount(),
                                Boolean.TRUE.equals(a.inSiSalary()))).toList());
        return handoffs.accept(hireId, new Accept(b.workerCategoryCode(), b.employeeCategoryCode(),
                b.workingRegimeCode(), b.hireDate(), asg, terms, salary, b.nationalIdType(), b.nationalId(),
                b.taxCode(), b.siNumber(), Boolean.TRUE.equals(b.acknowledgeWarnings()), b.signatoryName(),
                b.signatoryTitle(), b.genderCode(), b.nationalityCode()));
    }

    record TransferBody(@Size(max = 64) String reasonCode, LocalDate effectiveDate, @Valid AssignmentBody assignment,
            @Valid SalaryBody salary, @Size(max = 200) String signatoryName, @Size(max = 200) String signatoryTitle,
            @Size(max = 1000) String comment) {
    }

    /** PPL-P2C-10: the prefill of the "create transfer" form (assignment group; salary with hr.compensation.view). */
    @GetMapping("/{hireId}/transfer-prefill")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    HireHandoffService.TransferPrefill transferPrefill(@PathVariable UUID hireId) {
        return handoffs.transferPrefill(hireId);
    }

    /** PPL-P2C-10: an INTERNAL_TRANSFER as a job change (+ salary change) of the existing employment. */
    @PostMapping("/{hireId}/transfer")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    HireHandoffService.Transferred transfer(@PathVariable UUID hireId, @Valid @RequestBody TransferBody b) {
        return handoffs.transfer(hireId, new HireHandoffService.Transfer(b.reasonCode(), b.effectiveDate(),
                assignment(b.assignment()), salary(b.salary()), b.signatoryName(), b.signatoryTitle(), b.comment()));
    }

    private static AssignmentService.Attributes assignment(AssignmentBody a) {
        return a == null ? null : new AssignmentService.Attributes(a.orgUnitId(), a.positionId(), a.jobTitleId(),
                a.gradeId(), a.managerEmploymentId(), a.locationId(), a.costCentreId(), null, a.fte());
    }

    private static SalaryTerms salary(SalaryBody s) {
        return s == null ? null : new SalaryTerms(s.payBasis(), s.salaryKind(), s.baseSalaryAmount(),
                s.agreedNetAmount(), s.netGuaranteedScope(), s.siSalaryAmount(), s.currencyCode(), s.payScaleCode(),
                s.payScaleStepCode(), s.probationPct(), s.allowances() == null ? List.of()
                        : s.allowances().stream().map(a -> new Allowance(a.componentCode(), a.amount(),
                                Boolean.TRUE.equals(a.inSiSalary()))).toList());
    }

    record RejectBody(@NotBlank @Size(max = 64) String reasonCode, @NotBlank @Size(max = 1000) String reason) {
    }

    @PostMapping("/{hireId}/reject")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    Handoff reject(@PathVariable UUID hireId, @Valid @RequestBody RejectBody b) {
        return handoffs.reject(hireId, b.reasonCode(), b.reason());
    }

    /** PPL-P2C-09: the note of what was done is mandatory (1..500). */
    record ReviewDoneBody(String resolution) {
    }

    @PostMapping("/{hireId}/review-done")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_CREATE)
    Handoff reviewDone(@PathVariable UUID hireId, @RequestBody(required = false) ReviewDoneBody b) {
        return handoffs.resolveReview(hireId, b == null ? null : b.resolution());
    }
}
