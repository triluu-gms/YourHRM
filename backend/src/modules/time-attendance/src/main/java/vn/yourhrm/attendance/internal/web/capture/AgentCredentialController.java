package vn.yourhrm.attendance.internal.web.capture;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.AgentCredentialService;
import vn.yourhrm.attendance.internal.application.capture.AgentCredentialService.CredentialView;
import vn.yourhrm.attendance.internal.application.capture.AgentCredentialService.IssuedCredential;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** P2C Dev3 (BR-ATT-021, NFR-ATT-010): administration of the connector agent credentials of a device. */
@RestController
@Entitled("module.att")
@RequestMapping("/api/v1/attendance/devices/{deviceId}/agent-credentials")
class AgentCredentialController {

    private final AgentCredentialService credentials;

    AgentCredentialController(AgentCredentialService credentials) {
        this.credentials = credentials;
    }

    record IssueRequest(@NotBlank String label, Instant expiresAt) {
    }

    record RevokeRequest(@NotBlank String reason) {
    }

    @GetMapping
    @RequiresPermission(AttendancePermissions.DEVICE_VIEW)
    public List<CredentialView> list(@PathVariable UUID deviceId) {
        return credentials.list(deviceId);
    }

    /** The token is in this answer only; it is never shown again. */
    @PostMapping
    @RequiresPermission(AttendancePermissions.DEVICE_UPDATE)
    public ResponseEntity<IssuedCredential> issue(@PathVariable UUID deviceId, @Valid @RequestBody IssueRequest r) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(credentials.issue(deviceId, r.label(), r.expiresAt()));
    }

    @PostMapping("/{credentialId}/revoke")
    @RequiresPermission(AttendancePermissions.DEVICE_UPDATE)
    public CredentialView revoke(@PathVariable UUID deviceId, @PathVariable UUID credentialId,
            @Valid @RequestBody RevokeRequest r) {
        return credentials.revoke(deviceId, credentialId, r.reason());
    }
}
