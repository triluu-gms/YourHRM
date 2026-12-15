package vn.yourhrm.saas.internal.application.integration;

import java.time.Duration;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Idempotency of the public API's write requests (BR-SAAS-055): the answer to a POST is kept per client and
 * {@code Idempotency-Key} for {@code yhrm.saas.api.idempotency-window} (default 24 h) and replayed for the same request.
 */
@Service
public class IdempotencyService {

    public record Stored(String requestSha256, int status, String body) {
    }

    private final ApiClientStore store;
    private final BusinessClock clock;
    private final Duration window;

    public IdempotencyService(ApiClientStore store, BusinessClock clock,
            @Value("${yhrm.saas.api.idempotency-window:24h}") Duration window) {
        this.store = store;
        this.clock = clock;
        this.window = window;
    }

    @SaasTransactional(readOnly = true)
    public Optional<Stored> find(ApiCaller caller, String key) {
        return store.idempotent(caller.apiClientId(), key).map(i -> new Stored(i.requestSha256(), i.status(), i.body()));
    }

    @SaasTransactional
    public void save(ApiCaller caller, String key, String requestSha256, int status, String body) {
        store.saveIdempotent(caller.tenantId(), caller.apiClientId(), key, requestSha256, status, body,
                clock.now().plus(window));
    }
}
