package vn.yourhrm.people.internal.web.discipline;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.discipline.DisciplineService;
import vn.yourhrm.people.internal.application.discipline.DisciplineService.CaseView;
import vn.yourhrm.people.internal.application.discipline.DisciplineService.Hearing;
import vn.yourhrm.people.internal.application.discipline.DisciplineService.NewCase;
import vn.yourhrm.people.internal.application.discipline.DisciplineService.Proposal;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport;
import vn.yourhrm.people.internal.application.discipline.WorkSuspensionService;
import vn.yourhrm.people.internal.application.discipline.WorkSuspensionService.NewSuspension;
import vn.yourhrm.people.internal.application.discipline.WorkSuspensionService.SuspensionView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Discipline cases (BR-PPL-080/081/084) and work suspensions (BR-PPL-082). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class DisciplineController {

    private final DisciplineService discipline;
    private final WorkSuspensionService suspensions;

    DisciplineController(DisciplineService discipline, WorkSuspensionService suspensions) {
        this.discipline = discipline;
        this.suspensions = suspensions;
    }

    record ReasonRequest(String reason, Integer version) {
    }

    record EndRequest(LocalDate endedOn, String outcome, Integer version) {
    }

    @GetMapping("/discipline-cases")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_VIEW)
    public List<CaseView> list(@RequestParam(required = false) String status) {
        return discipline.list(status);
    }

    @PostMapping("/discipline-cases")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public ResponseEntity<CaseView> open(@RequestBody NewCase body) {
        return ResponseEntity.status(201).body(discipline.open(body));
    }

    @GetMapping("/discipline-cases/{caseId}")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_VIEW)
    public CaseView get(@PathVariable UUID caseId) {
        return discipline.get(caseId);
    }

    @GetMapping("/employments/{employmentId}/discipline-cases")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_VIEW)
    public List<CaseView> forEmployment(@PathVariable UUID employmentId) {
        return discipline.forEmployment(employmentId);
    }

    @PostMapping("/discipline-cases/{caseId}/hearing")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView hearing(@PathVariable UUID caseId, @RequestBody Hearing body) {
        return discipline.scheduleHearing(caseId, body);
    }

    /** The signed hearing minutes (P2C Dev8, gap 3). */
    @PostMapping(value = "/discipline-cases/{caseId}/minutes", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView minutes(@PathVariable UUID caseId, @RequestParam("file") MultipartFile file,
            @RequestParam("version") Integer version) throws IOException {
        return discipline.uploadMinutes(caseId, file.getOriginalFilename(), file.getContentType(), file.getBytes(),
                version);
    }

    @PostMapping("/discipline-cases/{caseId}/proposal")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView propose(@PathVariable UUID caseId, @RequestBody Proposal body) {
        return discipline.propose(caseId, body);
    }

    @PostMapping("/discipline-cases/{caseId}/cancel")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView cancel(@PathVariable UUID caseId, @RequestBody ReasonRequest body) {
        return discipline.cancel(caseId, body.reason(), body.version());
    }

    /** Closes a heard case without a sanction (P2C Dev8, gap 4). */
    @PostMapping("/discipline-cases/{caseId}/close")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView close(@PathVariable UUID caseId, @RequestBody ReasonRequest body) {
        return discipline.close(caseId, body.reason(), body.version());
    }

    @PostMapping("/discipline-cases/{caseId}/expunge")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public CaseView expunge(@PathVariable UUID caseId, @RequestBody ReasonRequest body) {
        return discipline.expungeEarly(caseId, body.reason(), body.version());
    }

    // ------------------------------------------------------------------------------------- work suspension

    /** Tenant-wide list in the caller's scope (P2C Dev8, gap 1). */
    @GetMapping("/work-suspensions")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_VIEW)
    public DisciplineSupport.Page<SuspensionView> suspensionList(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return suspensions.list(new DisciplineSupport.ListFilter(status, employmentId, legalEntityId, q, from, to,
                page, size));
    }

    @GetMapping("/employments/{employmentId}/work-suspensions")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_VIEW)
    public List<SuspensionView> suspensions(@PathVariable UUID employmentId) {
        return suspensions.forEmployment(employmentId);
    }

    @PostMapping("/work-suspensions")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public ResponseEntity<SuspensionView> suspend(@RequestBody NewSuspension body) {
        return ResponseEntity.status(201).body(suspensions.create(body));
    }

    @PostMapping("/work-suspensions/{id}/end")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public SuspensionView end(@PathVariable UUID id, @RequestBody EndRequest body) {
        return suspensions.end(id, body.endedOn(), body.outcome(), body.version());
    }

    @PostMapping("/work-suspensions/{id}/cancel")
    @RequiresPermission(PeoplePermissions.DISCIPLINE_UPDATE)
    public SuspensionView cancelSuspension(@PathVariable UUID id, @RequestBody ReasonRequest body) {
        return suspensions.cancel(id, body.reason(), body.version());
    }
}
