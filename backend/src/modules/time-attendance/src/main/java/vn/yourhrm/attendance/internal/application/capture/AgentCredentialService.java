package vn.yourhrm.attendance.internal.application.capture;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.domain.capture.AgentTokens;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.capture.AgentCredentialStore;
import vn.yourhrm.attendance.internal.infra.capture.AgentCredentialStore.Credential;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.ConnectorDevice;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * P2C Dev3 (BR-ATT-021, NFR-ATT-004 / 010): credentials of the on-premise connector agent. An administrator with
 * {@code att.device.update} on the device issues one (the token is answered once, only its hash is kept), lists and
 * revokes them; issue and revoke are audited. {@link #authenticate} checks a token inside the tenant it names (bound
 * by {@link AgentApiService}): unknown, revoked, expired or wrong secret = the same 401, and the device must still be an
 * active online device.
 */
@Service
public class AgentCredentialService {

    static final int MAX_ACTIVE_PER_DEVICE = 5;
    /** ATT-P2C-05: the expiry of a credential issued without one (12 months). */
    static final Duration DEFAULT_VALIDITY = Duration.ofDays(365);
    /** ATT-P2C-05: the furthest expiry from the issue (24 months); a credential without expiry is not issued. */
    static final Duration MAX_VALIDITY = Duration.ofDays(730);
    /** ATT-P2C-05: an active credential expiring within this is shown as "expiring soon". */
    static final Duration EXPIRING_SOON = Duration.ofDays(30);

    public record CredentialView(UUID id, UUID deviceId, String label, String secretHint, Instant expiresAt,
            Instant revokedAt, UUID revokedBy, String revokeReason, Instant lastUsedAt, Instant createdAt,
            UUID createdBy, boolean active, boolean expiringSoon, boolean noExpiry) {
    }

    /** The answer of an issue: the only time the token is shown. */
    public record IssuedCredential(CredentialView credential, String token) {
    }

    private final AgentCredentialStore store;
    private final CaptureStore devices;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    public AgentCredentialService(AgentCredentialStore store, CaptureStore devices, AuthorizationService authz,
            AuditLog audit, BusinessClock clock) {
        this.store = store;
        this.devices = devices;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    @AttTransactional(readOnly = true)
    public List<CredentialView> list(UUID deviceId) {
        visible(deviceId, AttendancePermissions.DEVICE_VIEW);
        Instant now = Instant.now();
        return store.ofDevice(deviceId).stream().map(c -> view(c, now)).toList();
    }

    @AttTransactional
    public IssuedCredential issue(UUID deviceId, String label, Instant expiresAt) {
        ConnectorDevice d = visible(deviceId, AttendancePermissions.DEVICE_UPDATE);
        if (!d.online()) {
            throw ApiException.conflict("device-not-online",
                    "Set up the device's connector (AGENT_PUSH / AGENT_PULL / DIRECT_PUSH) before issuing a credential");
        }
        String l = label == null ? "" : label.strip();
        if (l.isEmpty() || l.length() > 100) {
            throw ApiException.unprocessable("invalid-label", "The label is 1-100 characters");
        }
        Instant now = Instant.now();
        Instant expiry = expiryOf(expiresAt, now);
        long active = store.ofDevice(deviceId).stream().filter(c -> c.usable(now)).count();
        if (active >= MAX_ACTIVE_PER_DEVICE) {
            throw ApiException.conflict("too-many-credentials", "A device has at most " + MAX_ACTIVE_PER_DEVICE
                    + " active credentials; revoke one first");
        }
        UUID id = Ids.newId();
        String token = AgentTokens.issue(TenantContext.current().tenantId(), id);
        store.insert(id, deviceId, l, AgentTokens.hash(AgentTokens.secretOf(token)), AgentTokens.hint(token),
                expiry);
        Map<String, String> details = new LinkedHashMap<>();
        details.put("device", d.code());
        details.put("label", l);
        details.put("expiresAt", expiry.toString());
        audit.record(new BusinessAction("ISSUE_AGENT_CREDENTIAL", "att", "device_agent_credential", id,
                d.legalEntityId(), details));
        return new IssuedCredential(view(store.get(id).orElseThrow(), now), token);
    }

    @AttTransactional
    public CredentialView revoke(UUID deviceId, UUID credentialId, String reason) {
        ConnectorDevice d = visible(deviceId, AttendancePermissions.DEVICE_UPDATE);
        Credential c = store.get(credentialId).filter(x -> x.deviceId().equals(deviceId))
                .orElseThrow(() -> ApiException.notFound("Agent credential", credentialId));
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty() || r.length() > 500) {
            throw ApiException.unprocessable("reason-required", "Give the reason of the revocation (1-500)");
        }
        if (c.revokedAt() != null) {
            throw ApiException.conflict("credential-revoked", "The credential is already revoked");
        }
        store.revoke(credentialId, r);
        audit.record(new BusinessAction("REVOKE_AGENT_CREDENTIAL", "att", "device_agent_credential", credentialId,
                d.legalEntityId(), Map.of("device", d.code(), "reason", r)));
        return view(store.get(credentialId).orElseThrow(), Instant.now());
    }

    /**
     * The device a token may push for, in the bound tenant (the one the token names). Empty when the token does not
     * authenticate; a conflict when it does but the device is not an active online device any more.
     */
    @AttTransactional
    public Optional<ConnectorDevice> authenticate(AgentTokens.Parsed token) {
        Optional<byte[]> hash = store.secretHash(token.credentialId());
        if (hash.isEmpty() || !AgentTokens.matches(token, hash.get())) {
            return Optional.empty();
        }
        Credential c = store.get(token.credentialId()).orElseThrow();
        if (!c.usable(Instant.now())) {
            return Optional.empty();
        }
        ConnectorDevice d = devices.device(c.deviceId()).orElse(null);
        if (d == null) {
            return Optional.empty();
        }
        if (!d.online() || !"ACTIVE".equals(d.status())) {
            throw ApiException.conflict("device-not-online", "The device is not an active online device");
        }
        store.touch(c.id());
        return Optional.of(d);
    }

    /**
     * ATT-P2C-05: no expiry = 12 months from now; otherwise in the future and at most 24 months away. Credentials
     * issued before the decision without an expiry stay as they are (no automatic migration) and are listed with
     * {@code noExpiry} so that the administrator rotates them.
     */
    static Instant expiryOf(Instant requested, Instant now) {
        if (requested == null) {
            return now.plus(DEFAULT_VALIDITY);
        }
        if (!requested.isAfter(now)) {
            throw ApiException.unprocessable("invalid-expiry", "The expiry must be in the future");
        }
        if (requested.isAfter(now.plus(MAX_VALIDITY))) {
            throw ApiException.unprocessable("invalid-expiry",
                    "The expiry is at most " + MAX_VALIDITY.toDays() + " days after the issue");
        }
        return requested;
    }

    private ConnectorDevice visible(UUID id, String permission) {
        ConnectorDevice d = devices.device(id).orElseThrow(() -> ApiException.notFound("Device", id));
        if (!authz.scopeFor(permission, clock.today()).covers(d.legalEntityId(), null, d.locationId(), null)) {
            throw ApiException.notFound("Device", id);
        }
        return d;
    }

    private static CredentialView view(Credential c, Instant now) {
        return new CredentialView(c.id(), c.deviceId(), c.label(), c.secretHint(), c.expiresAt(), c.revokedAt(),
                c.revokedBy(), c.revokeReason(), c.lastUsedAt(), c.createdAt(), c.createdBy(), c.usable(now),
                c.usable(now) && c.expiresAt() != null && !c.expiresAt().isAfter(now.plus(EXPIRING_SOON)),
                c.revokedAt() == null && c.expiresAt() == null);
    }
}
