package vn.yourhrm.people.internal.web.rehire;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.rehire.RehireService;
import vn.yourhrm.people.internal.application.rehire.RehireService.Choice;
import vn.yourhrm.people.internal.application.rehire.RehireService.History;
import vn.yourhrm.people.internal.application.rehire.RehireService.Mode;
import vn.yourhrm.people.internal.application.rehire.RehireService.SeniorityView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Dev1 ppl-p2, BR-PPL-005: employment history of a person and the seniority choice of a rehire. */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people")
class RehireController {

    private final RehireService rehire;

    RehireController(RehireService rehire) {
        this.rehire = rehire;
    }

    record ChoiceBody(@NotNull Mode mode, LocalDate seniorityDate, List<UUID> previousEmploymentIds,
            @NotBlank @Size(max = 1000) String reason) {
    }

    @GetMapping("/persons/{personId}/employment-history")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public History history(@PathVariable UUID personId) {
        return rehire.history(personId);
    }

    @GetMapping("/employments/{employmentId}/seniority")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public SeniorityView seniority(@PathVariable UUID employmentId) {
        return rehire.seniority(employmentId);
    }

    @PutMapping("/employments/{employmentId}/seniority")
    @RequiresPermission(PeoplePermissions.EMPLOYMENT_UPDATE)
    public SeniorityView choose(@PathVariable UUID employmentId, @Valid @RequestBody ChoiceBody b) {
        return rehire.choose(employmentId, new Choice(b.mode(), b.seniorityDate(), b.previousEmploymentIds(),
                b.reason()));
    }
}
