package vn.yourhrm.people.internal.web.appraisal;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.appraisal.AppraisalAccess;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.CalibrateInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.CycleInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.Distribution;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.Finalised;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.GoalInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.Launched;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.SessionInput;
import vn.yourhrm.people.internal.application.appraisal.AppraisalCycleService.SessionView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.AppraisalView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.CycleView;
import vn.yourhrm.people.internal.application.appraisal.AppraisalRecords.GoalView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Appraisal cycles, cycle goals, calibration and finalisation (BR-PPL-090..093). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people/appraisal-cycles")
class AppraisalCycleController {

    record VersionRequest(Integer version) {
    }

    record PhaseRequest(String phase, Integer version) {
    }

    record CascadeRequest(BigDecimal weight) {
    }

    record CloseSessionRequest(String notes) {
    }

    private final AppraisalCycleService cycles;

    AppraisalCycleController(AppraisalCycleService cycles) {
        this.cycles = cycles;
    }

    @GetMapping
    @RequiresPermission(PeoplePermissions.APPRAISAL_VIEW)
    public List<CycleView> list(@RequestParam(required = false) String phase,
            @RequestParam(required = false) Integer year) {
        return cycles.list(phase, year);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PeoplePermissions.APPRAISAL_VIEW)
    public CycleView get(@PathVariable UUID id) {
        return cycles.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public CycleView create(@RequestBody CycleInput in) {
        return cycles.create(in);
    }

    @PutMapping("/{id}")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public CycleView update(@PathVariable UUID id, @RequestBody CycleInput in) {
        return cycles.update(id, in);
    }

    @PostMapping("/{id}/launch")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public Launched launch(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return cycles.launch(id, req.version() == null ? -1 : req.version());
    }

    @PostMapping("/{id}/phase")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public CycleView advance(@PathVariable UUID id, @RequestBody PhaseRequest req) {
        return cycles.advance(id, req.phase(), req.version() == null ? -1 : req.version());
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public CycleView cancel(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return cycles.cancel(id, req.version() == null ? -1 : req.version());
    }

    @GetMapping("/{id}/appraisals")
    @PublicEndpoint(reason = AppraisalAccess.REASON) // PPL-P2C-05
    public List<AppraisalView> appraisals(@PathVariable UUID id, @RequestParam(required = false) String status) {
        return cycles.appraisals(id, status);
    }

    @GetMapping("/{id}/goals")
    @PublicEndpoint(reason = AppraisalAccess.REASON) // PPL-P2C-05
    public List<GoalView> goals(@PathVariable UUID id) {
        return cycles.goals(id);
    }

    @PostMapping("/{id}/goals")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public GoalView addGoal(@PathVariable UUID id, @RequestBody GoalInput in) {
        return cycles.addGoal(id, in);
    }

    @PostMapping("/{id}/goals/{goalId}/cascade")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public Map<String, Integer> cascade(@PathVariable UUID id, @PathVariable UUID goalId,
            @RequestBody(required = false) CascadeRequest req) {
        return Map.of("cascaded", cycles.cascade(id, goalId, req == null ? null : req.weight()));
    }

    @GetMapping("/{id}/distribution")
    @RequiresPermission(PeoplePermissions.APPRAISAL_CALIBRATE)
    public Distribution distribution(@PathVariable UUID id) {
        return cycles.distribution(id);
    }

    @GetMapping("/{id}/calibration-sessions")
    @RequiresPermission(PeoplePermissions.APPRAISAL_CALIBRATE)
    public List<SessionView> sessions(@PathVariable UUID id) {
        return cycles.sessions(id);
    }

    @PostMapping("/{id}/calibration-sessions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.APPRAISAL_CALIBRATE)
    public SessionView openSession(@PathVariable UUID id, @RequestBody SessionInput in) {
        return cycles.openSession(id, in);
    }

    @PostMapping("/calibration-sessions/{sessionId}/close")
    @RequiresPermission(PeoplePermissions.APPRAISAL_CALIBRATE)
    public SessionView closeSession(@PathVariable UUID sessionId,
            @RequestBody(required = false) CloseSessionRequest req) {
        return cycles.closeSession(sessionId, req == null ? null : req.notes());
    }

    @PostMapping("/appraisals/{appraisalId}/calibrate")
    @RequiresPermission(PeoplePermissions.APPRAISAL_CALIBRATE)
    public AppraisalView calibrate(@PathVariable UUID appraisalId, @RequestBody CalibrateInput in) {
        return cycles.calibrate(appraisalId, in);
    }

    @PostMapping("/{id}/finalise")
    @RequiresPermission(PeoplePermissions.APPRAISAL_UPDATE)
    public Finalised finalise(@PathVariable UUID id, @RequestBody VersionRequest req) {
        return cycles.finalise(id, req.version() == null ? -1 : req.version());
    }
}
