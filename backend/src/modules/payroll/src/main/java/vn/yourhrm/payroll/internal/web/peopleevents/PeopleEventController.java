package vn.yourhrm.payroll.internal.web.peopleevents;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.peopleevents.PeopleEventIntakeService;
import vn.yourhrm.payroll.internal.application.peopleevents.PeopleEventIntakeService.IntakeView;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore.Intake;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * People events applied to payroll (BR-PAY-086 P2, BR-PAY-094): the intake list with what each event became
 * (variable input / deduction order), retry of the pending ones and ignore with a reason.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/people-events")
class PeopleEventController {

    record IgnoreRequest(String reason) {
    }

    private final PeopleEventIntakeService service;

    PeopleEventController(PeopleEventIntakeService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(PayrollPermissions.PEOPLE_EVENT_VIEW)
    public List<Intake> list(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) UUID employmentId, @RequestParam(required = false) String status,
            @RequestParam(required = false) String eventType) {
        return service.list(legalEntityId, employmentId, status, eventType);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PayrollPermissions.PEOPLE_EVENT_VIEW)
    public IntakeView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping("/{id}/retry")
    @RequiresPermission(PayrollPermissions.PEOPLE_EVENT_UPDATE)
    public IntakeView retry(@PathVariable UUID id) {
        return service.retry(id);
    }

    @PostMapping("/{id}/ignore")
    @RequiresPermission(PayrollPermissions.PEOPLE_EVENT_UPDATE)
    public IntakeView ignore(@PathVariable UUID id, @RequestBody IgnoreRequest request) {
        return service.ignore(id, request == null ? null : request.reason());
    }

    /** Retries every PENDING event of the tenant (e.g. after a pay calendar was published). */
    @PostMapping("/retry-pending")
    @RequiresPermission(PayrollPermissions.PEOPLE_EVENT_UPDATE)
    public Map<String, Integer> retryPending() {
        return Map.of("applied", service.retryPending());
    }
}
