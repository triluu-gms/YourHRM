package vn.yourhrm.attendance.internal.application.capture;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.HeartbeatAck;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService.JsonPunch;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.attendance.internal.domain.capture.AgentTokens;
import vn.yourhrm.attendance.internal.infra.capture.CaptureStore.ConnectorDevice;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * P2C Dev3 (BR-ATT-021 "connector agent cài on-premise", NFR-ATT-004 / 010): the minimal agent API. The agent sends its
 * device credential ({@link AgentTokens}); the tenant is the one the token names, bound here only after the shape of
 * the token was checked, and the credential is then verified inside that tenant under RLS: a token of another tenant
 * finds nothing. The T&amp;A entitlement of the tenant is checked like for every T&amp;A endpoint. Punches go through
 * the same port as the user-authenticated connector ({@link ConnectorService}), with the device's own legal entity /
 * location as the data scope. Every failure of the credential is the same 401.
 */
@Service
public class AgentApiService {

    static final String MODULE = "module.att";

    private final AgentCredentialService credentials;
    private final ConnectorService connectors;
    private final ObjectProvider<Entitlements> entitlements;

    public AgentApiService(AgentCredentialService credentials, ConnectorService connectors,
            ObjectProvider<Entitlements> entitlements) {
        this.credentials = credentials;
        this.connectors = connectors;
        this.entitlements = entitlements;
    }

    public HeartbeatAck heartbeat(String token, LocalDateTime deviceClock, String agentVersion, Integer buffered,
            Instant oldestBuffered) {
        return asDevice(token, d -> connectors.heartbeat(d, deviceClock, agentVersion, buffered, oldestBuffered));
    }

    public Receipt batch(String token, String batchId, LocalDateTime deviceClock, List<JsonPunch> punches) {
        return asDevice(token, d -> connectors.pushJson(d, scopeOf(d), batchId, deviceClock, punches));
    }

    public Receipt payload(String token, String batchId, LocalDateTime deviceClock, byte[] body) {
        return asDevice(token, d -> connectors.pushPayload(d, scopeOf(d), batchId, deviceClock, body));
    }

    /** The device's own data scope: its legal entity (and location). */
    static ScopePredicate scopeOf(ConnectorDevice d) {
        return new ScopePredicate(false, Set.of(d.legalEntityId()), Set.of(),
                d.locationId() == null ? Set.of() : Set.of(d.locationId()), Set.of());
    }

    private <T> T asDevice(String token, Function<ConnectorDevice, T> op) {
        AgentTokens.Parsed parsed = AgentTokens.parse(token).orElseThrow(AgentApiService::unauthorized);
        TenantContext ctx = new TenantContext(parsed.tenantId(), null, "att-agent:" + parsed.credentialId(),
                UUID.randomUUID().toString(), "vi");
        return call(ctx, () -> {
            ConnectorDevice d = credentials.authenticate(parsed).orElseThrow(AgentApiService::unauthorized);
            Entitlements e = entitlements.getIfAvailable();
            if (e != null && e.access(MODULE, null) != Entitlements.Access.ENABLED) {
                throw new ApiException(HttpStatus.FORBIDDEN, "feature-not-entitled",
                        "Time & Attendance is not enabled for this employer");
            }
            return op.apply(d);
        });
    }

    static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "invalid-device-credential",
                "The device credential is unknown, revoked or expired");
    }

    private static <T> T call(TenantContext ctx, Callable<T> op) {
        try {
            return TenantContext.callWith(ctx, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
