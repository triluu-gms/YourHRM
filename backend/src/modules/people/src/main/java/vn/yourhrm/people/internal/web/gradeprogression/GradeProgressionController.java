package vn.yourhrm.people.internal.web.gradeprogression;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.gradeprogression.GradeProgressionService;
import vn.yourhrm.people.internal.application.gradeprogression.GradeProgressionService.Eligibility;
import vn.yourhrm.people.internal.application.gradeprogression.GradeProgressionService.Extension;
import vn.yourhrm.people.internal.application.gradeprogression.GradeProgressionService.Rule;
import vn.yourhrm.people.internal.application.masschange.MassChangeService.BatchView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Dev1 ppl-p2, BR-PPL-042: grade step rules, step-period extensions, eligibility, due list and proposal. */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people")
class GradeProgressionController {

    private final GradeProgressionService service;

    GradeProgressionController(GradeProgressionService service) {
        this.service = service;
    }

    record RuleBody(@NotNull UUID gradeId, @Min(1) @Max(240) int intervalMonths, UUID nextGradeId,
            @NotNull LocalDate validFrom, @Size(max = 1000) String note) {
    }

    record EndBody(@NotNull LocalDate validTo) {
    }

    record ExtensionBody(@Min(1) @Max(60) int months, @NotNull LocalDate effectiveDate,
            @NotBlank @Size(max = 1000) String reason) {
    }

    record ProposalBody(LocalDate asOf, @Min(0) @Max(366) Integer withinDays, LocalDate effectiveFrom,
            @Size(max = 200) String title) {
    }

    @GetMapping("/grade-progression/rules")
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_VIEW)
    public List<Rule> rules(@RequestParam(required = false) LocalDate asOf) {
        return service.rules(asOf);
    }

    @PostMapping("/grade-progression/rules")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_MANAGE)
    public Rule createRule(@Valid @RequestBody RuleBody b) {
        return service.createRule(b.gradeId(), b.intervalMonths(), b.nextGradeId(), b.validFrom(), b.note());
    }

    @PostMapping("/grade-progression/rules/{id}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_MANAGE)
    public void endRule(@PathVariable UUID id, @Valid @RequestBody EndBody b) {
        service.endRule(id, b.validTo());
    }

    @GetMapping("/grade-progression/due")
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_VIEW)
    public List<Eligibility> due(@RequestParam(required = false) LocalDate asOf,
            @RequestParam(defaultValue = "60") int withinDays) {
        return service.due(asOf, withinDays);
    }

    @PostMapping("/grade-progression/proposals")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_MANAGE)
    public List<BatchView> propose(@Valid @RequestBody ProposalBody b) {
        return service.propose(b.asOf(), b.withinDays() == null ? 60 : b.withinDays(), b.effectiveFrom(), b.title());
    }

    @GetMapping("/employments/{employmentId}/grade-progression")
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_VIEW)
    public Eligibility eligibility(@PathVariable UUID employmentId, @RequestParam(required = false) LocalDate asOf) {
        return service.eligibility(employmentId, asOf);
    }

    @GetMapping("/employments/{employmentId}/grade-progression/extensions")
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_VIEW)
    public List<Extension> extensions(@PathVariable UUID employmentId) {
        return service.extensions(employmentId);
    }

    @PostMapping("/employments/{employmentId}/grade-progression/extensions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_MANAGE)
    public Extension extend(@PathVariable UUID employmentId, @Valid @RequestBody ExtensionBody b) {
        return service.extend(employmentId, b.months(), b.effectiveDate(), b.reason());
    }

    @PostMapping("/grade-progression/extensions/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.GRADE_PROGRESSION_MANAGE)
    public void cancelExtension(@PathVariable UUID id) {
        service.cancelExtension(id);
    }
}
