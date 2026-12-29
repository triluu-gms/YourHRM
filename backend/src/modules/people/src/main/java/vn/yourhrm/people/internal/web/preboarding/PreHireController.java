package vn.yourhrm.people.internal.web.preboarding;

import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.preboarding.PreHireService;
import vn.yourhrm.people.internal.application.preboarding.PreHireService.InvitationView;
import vn.yourhrm.people.internal.application.preboarding.PreHireService.IssuedLink;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** HR side of the pre-hire portal of direct hires (BR-PPL-061). */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class PreHireController {

    private final PreHireService preboarding;

    PreHireController(PreHireService preboarding) {
        this.preboarding = preboarding;
    }

    record ReviewRequest(String reason, @NotNull Integer version) {
    }

    record CancelRequest(String reason) {
    }

    @GetMapping("/preboarding")
    @RequiresPermission(PeoplePermissions.PREBOARDING_VIEW)
    public List<InvitationView> list(@RequestParam(required = false) String status) {
        return preboarding.list(status);
    }

    @GetMapping("/employments/{employmentId}/preboarding")
    @RequiresPermission(PeoplePermissions.PREBOARDING_VIEW)
    public ResponseEntity<InvitationView> get(@PathVariable UUID employmentId) {
        return preboarding.forEmployment(employmentId).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/employments/{employmentId}/preboarding")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public InvitationView prepare(@PathVariable UUID employmentId) {
        preboarding.prepare(employmentId, false);
        return preboarding.forEmployment(employmentId).orElseThrow();
    }

    @PostMapping("/employments/{employmentId}/preboarding/link")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public IssuedLink link(@PathVariable UUID employmentId) {
        return preboarding.issueLink(employmentId);
    }

    @PostMapping("/employments/{employmentId}/preboarding/cancel")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public InvitationView cancel(@PathVariable UUID employmentId, @RequestBody(required = false) CancelRequest r) {
        return preboarding.cancel(employmentId, r == null ? null : r.reason());
    }

    @PostMapping("/preboarding-items/{itemId}/verify")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public InvitationView verify(@PathVariable UUID itemId, @RequestBody ReviewRequest r) {
        return preboarding.verify(itemId, r.version());
    }

    @PostMapping("/preboarding-items/{itemId}/reject")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public InvitationView reject(@PathVariable UUID itemId, @RequestBody ReviewRequest r) {
        return preboarding.reject(itemId, r.version(), r.reason());
    }

    @PostMapping("/preboarding-items/{itemId}/waive")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public InvitationView waive(@PathVariable UUID itemId, @RequestBody ReviewRequest r) {
        return preboarding.waive(itemId, r.version(), r.reason());
    }

    /** The full value of a sensitive item (SI number) for HR; audited. */
    @GetMapping("/preboarding-items/{itemId}/value")
    @RequiresPermission(PeoplePermissions.PREBOARDING_MANAGE)
    public Map<String, String> reveal(@PathVariable UUID itemId) {
        String v = preboarding.reveal(itemId);
        return Map.of("value", v == null ? "" : v);
    }
}
