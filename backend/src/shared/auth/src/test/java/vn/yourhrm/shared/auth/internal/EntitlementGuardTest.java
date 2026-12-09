package vn.yourhrm.shared.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.common.entitlement.Entitlements;

class EntitlementGuardTest {

    static class Handlers {
        @Entitled("module.pay")
        public void pay() {
        }

        public void free() {
        }
    }

    @Entitled({"module.att", "feature.att.geo"})
    static class GatedHandlers {
        public void any() {
        }
    }

    static EntitlementGuard guard(Set<String> enabled) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (enabled != null) {
            beans.addBean("entitlements", (Entitlements) (key, le) -> enabled.contains(key));
        }
        return new EntitlementGuard(beans.getBeanProvider(Entitlements.class));
    }

    static boolean call(EntitlementGuard g, Object bean, String method, MockHttpServletResponse res) throws Exception {
        return g.preHandle(new MockHttpServletRequest(), res, new HandlerMethod(bean, method));
    }

    @Test
    void refusesAFeatureTheTenantHasNotBought() throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(call(guard(Set.of("module.core")), new Handlers(), "pay", res)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("feature-not-entitled", "module.pay");
    }

    @Test
    void letsEntitledAndUndeclaredHandlersThrough() throws Exception {
        assertThat(call(guard(Set.of("module.pay")), new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
        assertThat(call(guard(Set.of()), new Handlers(), "free", new MockHttpServletResponse())).isTrue();
    }

    @Test
    void aClassLevelDeclarationNeedsEveryKey() throws Exception {
        assertThat(call(guard(Set.of("module.att")), new GatedHandlers(), "any", new MockHttpServletResponse()))
                .isFalse();
        assertThat(call(guard(Set.of("module.att", "feature.att.geo")), new GatedHandlers(), "any",
                new MockHttpServletResponse())).isTrue();
    }

    @Test
    void withoutAnImplementationNothingIsGated() throws Exception {
        assertThat(call(guard(null), new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
    }
}
