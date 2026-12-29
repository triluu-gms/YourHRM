package vn.yourhrm.people.internal.web.training;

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
import vn.yourhrm.people.internal.application.training.TrainingBondService;
import vn.yourhrm.people.internal.application.training.TrainingBondService.BondInput;
import vn.yourhrm.people.internal.application.training.TrainingBondService.BondView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Training commitments / contracts and their refund on early leave (BR-PPL-101). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/training-bonds")
class TrainingBondController {

    record SignRequest(LocalDate signedDate, UUID documentId, Integer version) {
    }

    record VersionRequest(Integer version) {
    }

    record WaiveRequest(String reason, Integer version) {
    }

    private final TrainingBondService bonds;

    TrainingBondController(TrainingBondService bonds) {
        this.bonds = bonds;
    }

    @GetMapping
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public List<BondView> list(@RequestParam(required = false) String status) {
        return bonds.list(status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PeoplePermissions.TRAINING_VIEW)
    public BondView get(@PathVariable UUID id) {
        return bonds.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.TRAINING_BOND_UPDATE)
    public BondView create(@RequestBody BondInput in) {
        return bonds.create(in);
    }

    @PostMapping("/{id}/sign")
    @RequiresPermission(PeoplePermissions.TRAINING_BOND_UPDATE)
    public BondView sign(@PathVariable UUID id, @RequestBody SignRequest req) {
        return bonds.sign(id, req.signedDate(), req.documentId(), req.version());
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PeoplePermissions.TRAINING_BOND_UPDATE)
    public BondView cancel(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return bonds.cancel(id, req.version());
    }

    @PostMapping("/{id}/request-refund")
    @RequiresPermission(PeoplePermissions.TRAINING_BOND_UPDATE)
    public BondView requestRefund(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return bonds.requestRefund(id, req.version());
    }

    @PostMapping("/{id}/waive")
    @RequiresPermission(PeoplePermissions.TRAINING_BOND_UPDATE)
    public BondView waive(@PathVariable UUID id, @RequestBody WaiveRequest req) {
        return bonds.waive(id, req.reason(), req.version());
    }
}
