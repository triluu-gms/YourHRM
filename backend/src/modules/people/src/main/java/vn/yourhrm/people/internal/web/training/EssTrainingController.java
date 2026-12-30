package vn.yourhrm.people.internal.web.training;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.training.TrainingBondService;
import vn.yourhrm.people.internal.application.training.TrainingBondService.BondView;
import vn.yourhrm.people.internal.application.training.TrainingService;
import vn.yourhrm.people.internal.application.training.TrainingService.EnrolmentView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** My training (ESS, SELF scope): open classes, self-enrolment, my enrolments and commitments (BR-PPL-100/101). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/me")
class EssTrainingController {

    record EnrolRequest(String note) {
    }

    private final TrainingService training;
    private final TrainingBondService bonds;

    EssTrainingController(TrainingService training, TrainingBondService bonds) {
        this.training = training;
        this.bonds = bonds;
    }

    @GetMapping("/training-sessions")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<Map<String, Object>> open() {
        return training.openForMe();
    }

    @PostMapping("/training-sessions/{id}/enrol")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public EnrolmentView enrol(@PathVariable UUID id, @RequestBody(required = false) EnrolRequest req) {
        return training.selfEnrol(id, req == null ? null : req.note());
    }

    @PostMapping("/training-enrolments/{id}/withdraw")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public EnrolmentView withdraw(@PathVariable UUID id) {
        return training.withdraw(id, true);
    }

    @GetMapping("/training-enrolments")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<EnrolmentView> enrolments() {
        return training.myEnrolments();
    }

    @GetMapping("/training-bonds")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<BondView> bonds() {
        return bonds.mine();
    }
}
