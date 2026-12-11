package vn.yourhrm.shared.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.error.ApiException;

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

        @Baseline("baseline.att.calendar_read")
        public void calendar() {
        }

        @Entitled("module.pay")
        public void payInstead() {
        }
    }

    @Baseline("baseline.people.master")
    static class AlwaysOn {
        public void master() {
        }
    }

    static EntitlementGuard guard(Set<String> enabled) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (enabled != null) {
            beans.addBean("entitlements", (Entitlements) (key, le) -> enabled.contains(key));
        }
        return guard(beans);
    }

    static EntitlementGuard guard(StaticListableBeanFactory beans) {
        beans.addBean("check", new EntitlementCheck(beans.getBeanProvider(Entitlements.class),
                beans.getBeanProvider(LegalEntityLookup.class)));
        return new EntitlementGuard(beans.getBeanProvider(Entitlements.class),
                beans.getBeanProvider(EntitlementCheck.class));
    }

    static boolean call(EntitlementGuard g, Object bean, String method, MockHttpServletResponse res) throws Exception {
        return call(g, "GET", bean, method, res);
    }

    static boolean call(EntitlementGuard g, String httpMethod, Object bean, String method,
            MockHttpServletResponse res) throws Exception {
        return g.preHandle(new MockHttpServletRequest(httpMethod, "/api/x"), res, new HandlerMethod(bean, method));
    }

    /** {@code module.pay} ended (READ_ONLY), everything else not bought. */
    static EntitlementGuard endedPay() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("entitlements", new Entitlements() {
            @Override
            public boolean isEnabled(String key, java.util.UUID le) {
                return false;
            }

            @Override
            public Access access(String key, java.util.UUID le) {
                return "module.pay".equals(key) ? Access.READ_ONLY : Access.NONE;
            }
        });
        return guard(beans);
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
    void anEndedFeatureAnswersReadsAndRefusesChanges() throws Exception {
        assertThat(call(endedPay(), "GET", new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
        assertThat(call(endedPay(), "HEAD", new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(call(endedPay(), "POST", new Handlers(), "pay", res)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("feature-read-only", "module.pay");
        assertThat(call(endedPay(), "DELETE", new Handlers(), "pay", new MockHttpServletResponse())).isFalse();
    }

    @Test
    void aMethodDeclarationReplacesTheClassOne() throws Exception {
        assertThat(call(guard(Set.of()), new GatedHandlers(), "calendar", new MockHttpServletResponse())).isTrue();
        assertThat(call(guard(Set.of("module.pay")), new GatedHandlers(), "payInstead",
                new MockHttpServletResponse())).isTrue();
        assertThat(call(guard(Set.of("module.att", "feature.att.geo")), new GatedHandlers(), "payInstead",
                new MockHttpServletResponse())).isFalse();
        assertThat(call(guard(Set.of()), new AlwaysOn(), "master", new MockHttpServletResponse())).isTrue();
    }

    static final UUID LE_A = UUID.fromString("01900000-0000-7000-8000-00000000000a");
    static final UUID LE_B = UUID.fromString("01900000-0000-7000-8000-00000000000b");
    static final UUID RUN_OF_B = UUID.fromString("01900000-0000-7000-8000-0000000000b1");

    @Entitled(value = "module.pay", legalEntityOf = "pay.run")
    static class RunHandlers {
        public void run() {
        }
    }

    /** {@code module.pay} bought for legal entity A only; run RUN_OF_B belongs to B. */
    static EntitlementGuard payForA() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("entitlements", (Entitlements) (key, le) -> le == null || LE_A.equals(le));
        beans.addBean("runs", new LegalEntityLookup() {
            @Override
            public Set<String> kinds() {
                return Set.of("pay.run");
            }

            @Override
            public Optional<UUID> legalEntityOf(String kind, UUID id) {
                return RUN_OF_B.equals(id) ? Optional.of(LE_B) : Optional.empty();
            }
        });
        return guard(beans);
    }

    static boolean call(EntitlementGuard g, MockHttpServletRequest req, Object bean, String method,
            MockHttpServletResponse res) throws Exception {
        return g.preHandle(req, res, new HandlerMethod(bean, method));
    }

    @Test
    void theLegalEntityTheRequestNamesIsChecked() throws Exception {
        MockHttpServletRequest forA = new MockHttpServletRequest("POST", "/api/x");
        forA.addParameter("legalEntityId", LE_A.toString());
        assertThat(call(payForA(), forA, new Handlers(), "pay", new MockHttpServletResponse())).isTrue();

        MockHttpServletRequest forB = new MockHttpServletRequest("POST", "/api/x");
        forB.addParameter("legalEntityId", LE_B.toString());
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(call(payForA(), forB, new Handlers(), "pay", res)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("feature-not-entitled", LE_B.toString());

        MockHttpServletRequest both = new MockHttpServletRequest("GET", "/api/x");
        both.addParameter("legalEntityId", LE_A + "," + LE_B);
        assertThat(call(payForA(), both, new Handlers(), "pay", new MockHttpServletResponse())).isFalse();

        MockHttpServletRequest inPath = new MockHttpServletRequest("GET", "/api/x");
        inPath.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("legalEntityId", LE_B.toString()));
        assertThat(call(payForA(), inPath, new Handlers(), "pay", new MockHttpServletResponse())).isFalse();

        MockHttpServletRequest none = new MockHttpServletRequest("GET", "/api/x");
        none.addParameter("legalEntityId", "not-a-uuid");
        assertThat(call(payForA(), none, new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
    }

    @Test
    void theLegalEntityOfTheAddressedRecordIsChecked() throws Exception {
        MockHttpServletRequest runOfB = new MockHttpServletRequest("POST", "/api/runs/x/calculate");
        runOfB.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, Map.of("id", RUN_OF_B.toString()));
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(call(payForA(), runOfB, new RunHandlers(), "run", res)).isFalse();
        assertThat(res.getContentAsString()).contains("feature-not-entitled", LE_B.toString());

        MockHttpServletRequest unknownRun = new MockHttpServletRequest("POST", "/api/runs/x/calculate");
        unknownRun.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE,
                Map.of("id", UUID.randomUUID().toString()));
        assertThat(call(payForA(), unknownRun, new RunHandlers(), "run", new MockHttpServletResponse())).isTrue();

        MockHttpServletRequest create = new MockHttpServletRequest("POST", "/api/runs");
        assertThat(call(payForA(), create, new RunHandlers(), "run", new MockHttpServletResponse())).isTrue();
    }

    @Test
    void aServiceChecksALegalEntityFoundInTheBody() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("entitlements", (Entitlements) (key, le) -> le == null || LE_A.equals(le));
        EntitlementCheck check = new EntitlementCheck(beans.getBeanProvider(Entitlements.class),
                beans.getBeanProvider(LegalEntityLookup.class));
        check.requireChange("module.pay", LE_A);
        assertThatThrownBy(() -> check.requireChange("module.pay", LE_B)).isInstanceOf(ApiException.class)
                .satisfies(e -> {
                    assertThat(((ApiException) e).code()).isEqualTo("feature-not-entitled");
                    assertThat(((ApiException) e).status().value()).isEqualTo(403);
                });
        assertThatThrownBy(() -> check.requireChange("module.pay", "pay.run", LE_A))
                .isInstanceOf(IllegalStateException.class);
        new EntitlementCheck(new StaticListableBeanFactory().getBeanProvider(Entitlements.class),
                beans.getBeanProvider(LegalEntityLookup.class)).requireChange("module.pay", LE_B);
    }

    @Test
    void withoutAnImplementationNothingIsGated() throws Exception {
        assertThat(call(guard((Set<String>) null), new Handlers(), "pay", new MockHttpServletResponse())).isTrue();
    }
}
