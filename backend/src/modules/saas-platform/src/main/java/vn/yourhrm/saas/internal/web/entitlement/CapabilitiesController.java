package vn.yourhrm.saas.internal.web.entitlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
import vn.yourhrm.saas.internal.domain.entitlement.PlanTerms;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * What the caller's tenant may use (BR-SAAS-008, PR-18): the SPA hides menus and actions of modules and features the
 * tenant has not bought. Only names, flags and limits; no prices, no billing data.
 */
@RestController
@RequestMapping("/api/v1/saas/me")
class CapabilitiesController {

    record PlanView(String code, int version, String subscriptionStatus) {
    }

    record FeatureView(String key, boolean enabled, String source) {
    }

    record CapabilitiesView(LocalDate asOf, UUID legalEntityId, PlanView plan, List<String> modules,
            List<FeatureView> features, Map<String, BigDecimal> limits) {
    }

    private final EntitlementService entitlements;

    CapabilitiesController(EntitlementService entitlements) {
        this.entitlements = entitlements;
    }

    @GetMapping("/capabilities")
    @PublicEndpoint(reason = "Every authenticated tenant user may see what their own tenant has bought")
    public CapabilitiesView capabilities(@RequestParam(required = false) UUID legalEntityId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        Capabilities c = entitlements.capabilities(legalEntityId, asOf);
        PlanTerms p = c.plan();
        List<String> modules = c.features().entrySet().stream()
                .filter(e -> e.getKey().startsWith("module.") && e.getValue().enabled())
                .map(e -> e.getKey().substring("module.".length())).toList();
        return new CapabilitiesView(c.asOf(), c.legalEntityId(),
                p == null ? null : new PlanView(p.planCode(), p.planVersion(), p.subscriptionStatus()), modules,
                c.features().entrySet().stream()
                        .map(e -> new FeatureView(e.getKey(), e.getValue().enabled(), e.getValue().source())).toList(),
                c.limits().entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().value(),
                        (a, b) -> a, java.util.TreeMap::new)));
    }
}
