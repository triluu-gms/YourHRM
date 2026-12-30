package vn.yourhrm.core.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import vn.yourhrm.core.internal.domain.MinuteWindowLimiter;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** NFR-CORE-014 (P2C Dev1): per user and per tenant limits, 429 with Retry-After. */
class RequestRateLimitInterceptorTest {

    public void endpoint() {
    }

    private final HandlerMethod handler;

    RequestRateLimitInterceptorTest() throws NoSuchMethodException {
        Method m = RequestRateLimitInterceptorTest.class.getMethod("endpoint");
        handler = new HandlerMethod(this, m);
    }

    private boolean call(RequestRateLimitInterceptor i, UUID tenant, UUID user, MockHttpServletResponse res)
            throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, user, "id-" + user, "r", "vi-VN"),
                () -> i.preHandle(new MockHttpServletRequest("GET", "/api/v1/core/me"), res, handler));
    }

    @Test
    void aUserOverTheLimitGets429AndOtherUsersAreNotAffectedUntilTheTenantLimit() throws Exception {
        RequestRateLimitInterceptor i = new RequestRateLimitInterceptor(new MinuteWindowLimiter(Clock.systemUTC()),
                2, 3);
        UUID tenant = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        assertThat(call(i, tenant, alice, new MockHttpServletResponse())).isTrue();
        assertThat(call(i, tenant, alice, new MockHttpServletResponse())).isTrue();
        MockHttpServletResponse refused = new MockHttpServletResponse();
        assertThat(call(i, tenant, alice, refused)).isFalse();
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isNotBlank();
        assertThat(refused.getContentAsString()).contains("\"code\":\"rate-limited\"").contains("\"scope\":\"user\"");

        assertThat(call(i, tenant, bob, new MockHttpServletResponse())).isTrue(); // tenant: 3rd counted request
        MockHttpServletResponse tenantFull = new MockHttpServletResponse();
        assertThat(call(i, tenant, bob, tenantFull)).isFalse();
        assertThat(tenantFull.getContentAsString()).contains("\"scope\":\"tenant\"");
        assertThat(call(i, UUID.randomUUID(), bob, new MockHttpServletResponse())).isTrue(); // another tenant
    }

    @Test
    void requestsWithoutATenantAreNotCounted() throws Exception {
        RequestRateLimitInterceptor i = new RequestRateLimitInterceptor(new MinuteWindowLimiter(Clock.systemUTC()),
                0, 0);
        assertThat(i.preHandle(new MockHttpServletRequest(), new MockHttpServletResponse(), handler)).isTrue();
    }
}
