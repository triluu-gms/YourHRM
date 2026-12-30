package vn.yourhrm.people.internal.web.masschange;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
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
import vn.yourhrm.people.internal.application.masschange.MassChangeService;
import vn.yourhrm.people.internal.application.masschange.MassChangeService.BatchView;
import vn.yourhrm.people.internal.application.masschange.MassChangeService.Create;
import vn.yourhrm.people.internal.application.masschange.MassChangeService.ItemView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Dev1 ppl-p2, BR-PPL-036 / NFR-PPL-004: mass change batches. The run is asynchronous: poll {@code GET /{id}} for
 * progress and {@code GET /{id}/items?status=FAILED} for the error list; fix or skip failed rows, then re-run.
 */
@Baseline("baseline.people.master")
@RestController
@RequestMapping("/api/v1/people/mass-changes")
class MassChangeController {

    private final MassChangeService service;

    MassChangeController(MassChangeService service) {
        this.service = service;
    }

    record CreateBody(@NotBlank @Size(max = 200) String title, @NotBlank String reasonCode,
            @NotNull LocalDate effectiveDate, Map<String, UUID> template, List<UUID> employmentIds,
            List<UUID> orgUnitIds, @Size(max = 200) String signatoryName, @Size(max = 200) String signatoryTitle,
            @Size(max = 2000) String comment) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public BatchView create(@Valid @RequestBody CreateBody b) {
        return service.create(new Create(b.title(), b.reasonCode(), b.effectiveDate(), b.template(),
                b.employmentIds(), b.orgUnitIds(), b.signatoryName(), b.signatoryTitle(), b.comment()));
    }

    @GetMapping
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public List<BatchView> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @GetMapping("/{id}")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public BatchView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @GetMapping("/{id}/items")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public List<ItemView> items(@PathVariable UUID id, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "100") int limit) {
        return service.items(id, status, offset, limit);
    }

    @PostMapping("/{id}/submit")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public BatchView submit(@PathVariable UUID id) {
        return service.submit(id);
    }

    @PostMapping("/{id}/cancel")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public BatchView cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }

    @PostMapping("/{id}/rerun")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public BatchView rerun(@PathVariable UUID id) {
        return service.rerun(id);
    }

    @PutMapping("/{id}/items/{itemId}/target")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public ItemView fix(@PathVariable UUID id, @PathVariable UUID itemId, @RequestBody Map<String, UUID> target) {
        return service.fixItem(id, itemId, target);
    }

    @PostMapping("/{id}/items/{itemId}/skip")
    @RequiresPermission(PeoplePermissions.MASS_CHANGE_MANAGE)
    public ItemView skip(@PathVariable UUID id, @PathVariable UUID itemId) {
        return service.skipItem(id, itemId);
    }
}
