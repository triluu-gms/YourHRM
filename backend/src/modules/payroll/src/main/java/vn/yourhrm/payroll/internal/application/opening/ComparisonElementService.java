package vn.yourhrm.payroll.internal.application.opening;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollComparisonElements;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The payroll side of the pre-go-live comparison (US-PAY-108, BR-SAAS-073): the element codes a COMPARISON run's
 * results can be compared on (the totals of the gross-to-net, the kernel lines and the tenant's components) and the
 * mapping of the customer's payroll-register columns to them, kept as the setting
 * {@code pay.comparison_element_map} ({@code {"LUONG_CB": "BASE_SALARY", ...}}, per legal entity). The variance
 * report itself is SaaS's; the COMPARISON run (never approvable, DDL {@code payroll_run_approvable_ck}) is created by
 * the run lifecycle (EP-PAY-04).
 */
@Service
public class ComparisonElementService implements PayrollComparisonElements, SettingCatalogue {

    static final String MAP_SETTING = "pay.comparison_element_map";

    /** The totals of {@code CalcResult.Totals}, compared as elements too. */
    static final List<String> TOTALS = List.of("TOTAL.GROSS", "TOTAL.EMPLOYEE_INSURANCE", "TOTAL.EMPLOYER_INSURANCE",
            "TOTAL.TAXABLE_INCOME", "TOTAL.FAMILY_DEDUCTION", "TOTAL.ASSESSABLE", "TOTAL.PIT", "TOTAL.DEDUCTIONS",
            "TOTAL.NET");

    static final List<String> KERNEL = List.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY, KernelCodes.OT_PAY,
            KernelCodes.NIGHT_PAY, KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE, KernelCodes.SI_ER,
            KernelCodes.HI_ER, KernelCodes.UI_ER, KernelCodes.OA_OD_ER, KernelCodes.TU_EE, KernelCodes.TU_ER,
            KernelCodes.PIT, KernelCodes.NET_PAY, KernelCodes.LOAN_RECOVERY, KernelCodes.ADVANCE_RECOVERY);

    /** @param unknownTargets mapped payroll codes that are no element (fix the setting) */
    public record ElementsView(UUID legalEntityId, List<String> elements, Map<String, String> mapping,
            List<String> unknownTargets) {
    }

    private final ComponentStore components;
    private final ObjectProvider<Settings> settings;
    private final AuthorizationService authz;
    private final BusinessClock clock;

    ComparisonElementService(ComponentStore components, ObjectProvider<Settings> settings,
            AuthorizationService authz, BusinessClock clock) {
        this.components = components;
        this.settings = settings;
        this.authz = authz;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(MAP_SETTING, "JSON", List.of(), Map.of(),
                Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                "Ánh xạ cột bảng lương của khách hàng sang mã phần tử của Payroll cho kỳ chạy so sánh trước go-live",
                "Mapping of the customer's payroll-register columns to Payroll element codes (comparison run)"));
    }

    @PayTransactional(readOnly = true)
    public ElementsView view(UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.OPENING_LOAD,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        List<String> elements = elementCodes();
        Map<String, String> mapping = mapping(legalEntityId);
        List<String> unknown = mapping.values().stream().filter(v -> !elements.contains(v)).distinct().sorted()
                .toList();
        return new ElementsView(legalEntityId, elements, mapping, unknown);
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<String> elementCodes() {
        Set<String> out = new TreeSet<>(TOTALS);
        out.addAll(KERNEL);
        components.components(null, "ACTIVE").forEach(c -> out.add(c.data().code()));
        return List.copyOf(out);
    }

    @Override
    public Map<String, String> mapping(UUID legalEntityId) {
        Settings s = settings.getIfAvailable();
        Map<String, String> out = new TreeMap<>();
        if (s == null) {
            return out;
        }
        try {
            Object v = s.value(MAP_SETTING, new Settings.Scope(legalEntityId, null), clock.today());
            if (v instanceof Map<?, ?> m) {
                m.forEach((k, x) -> {
                    if (x != null) {
                        out.put(String.valueOf(k), String.valueOf(x));
                    }
                });
            }
        } catch (RuntimeException e) {
            // no mapping configured
        }
        return out;
    }
}
