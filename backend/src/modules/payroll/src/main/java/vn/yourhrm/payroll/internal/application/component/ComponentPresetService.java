package vn.yourhrm.payroll.internal.application.component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentView;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.FlagsInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionView;
import vn.yourhrm.payroll.internal.application.pit.PitCapResolver;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.pit.PitPresets;
import vn.yourhrm.payroll.internal.domain.pit.PitPresets.Preset;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Creates the partially PIT-exempt allowances of {@link PitPresets} that the tenant does not have yet (BR-PAY-003,
 * US-PAY-012), through the catalogue's public operations (so every BR-PAY-001/002/004 rule applies). Idempotent: a
 * preset is matched by its code and an existing component is never changed.
 *
 * <ul>
 * <li>A <b>statutory</b> preset (meal, uniform, housing) gets an ALLOWANCE component and an ACTIVE MANUAL version
 * from {@code validFrom}, PARTIAL_EXEMPT with its LPS cap key and period. When LPS does not define the key on that
 * date a warning is returned (the run will fail closed until the pack has it); the component is still created.
 * <li>A <b>company-policy</b> preset (phone, fuel, business travel) needs the company's cap amount
 * ({@code companyCaps[code]}): with it, the same ACTIVE version with {@code pitCapAmount}. Without it only the
 * component is created, with <em>no version</em>, and it is listed as incomplete: BR-PAY-002 refuses a
 * PARTIAL_EXEMPT version without a cap (even DRAFT), a placeholder amount would invent policy and a TAXABLE
 * placeholder would contradict the preset. Calling again with the amount adds the version to a preset component that
 * still has none ({@code completed}); a component that has versions is left alone ({@code existing}).
 * </ul>
 */
@Service
public class ComponentPresetService {

    /**
     * @param validFrom  start of the preset versions; null = first day of the current month (Vietnam business date)
     * @param companyCaps company-policy cap amount per preset code (ALW_PHONE, ALW_FUEL, ALW_TRAVEL), VND per month
     */
    public record PresetRequest(LocalDate validFrom, Map<String, BigDecimal> companyCaps) {
    }

    public record Incomplete(String code, String reason) {
    }

    public record PresetResult(LocalDate validFrom, List<String> created, List<String> completed,
            List<String> existing, List<Incomplete> incomplete, List<String> warnings) {
    }

    private final ComponentCatalogueService catalogue;
    private final PitCapResolver caps;
    private final BusinessClock clock;

    public ComponentPresetService(ComponentCatalogueService catalogue, PitCapResolver caps, BusinessClock clock) {
        this.catalogue = catalogue;
        this.caps = caps;
        this.clock = clock;
    }

    @PayTransactional
    public PresetResult createMissing(PresetRequest in) {
        Map<String, BigDecimal> amounts = in == null || in.companyCaps() == null ? Map.of() : in.companyCaps();
        Set<String> unknown = amounts.keySet().stream()
                .filter(code -> PitPresets.byCode(code) == null || !PitPresets.byCode(code).companyPolicy())
                .collect(Collectors.toCollection(java.util.TreeSet::new));
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("preset-cap-not-applicable", "Only the company-policy presets "
                    + companyCodes() + " take a cap amount; not " + unknown, Map.of("codes", List.copyOf(unknown)));
        }
        LocalDate from = in != null && in.validFrom() != null ? in.validFrom() : clock.today().withDayOfMonth(1);
        Map<String, ComponentView> have = catalogue.list(null, null).stream()
                .collect(Collectors.toMap(ComponentView::code, c -> c));
        List<String> created = new ArrayList<>();
        List<String> completed = new ArrayList<>();
        List<String> existing = new ArrayList<>();
        List<Incomplete> incomplete = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (Preset p : PitPresets.ALL) {
            BigDecimal amount = amounts.get(p.code());
            ComponentView current = have.get(p.code());
            if (current != null) {
                if (p.companyPolicy() && amount != null && catalogue.versions(current.id()).isEmpty()) {
                    addActiveVersion(current.id(), p, amount, from);
                    completed.add(p.code());
                } else {
                    existing.add(p.code());
                }
                continue;
            }
            ComponentView c = catalogue.create(new ComponentInput(p.code(), p.nameVi(), p.nameEn(),
                    ComponentType.ALLOWANCE.name(), p.contractAllowance()));
            created.add(p.code());
            if (p.companyPolicy() && amount == null) {
                incomplete.add(new Incomplete(p.code(), "Company-policy cap: add a version with the company's cap"
                        + " amount (pitCapAmount), or call again with companyCaps." + p.code()));
                continue;
            }
            if (!p.companyPolicy() && !caps.defined(p.capKey(), Scope.tenant(), from)) {
                warnings.add("Legal parameter " + p.capKey() + " is not defined on " + from + ": " + p.code()
                        + " cannot be calculated until the legal pack has it");
            }
            addActiveVersion(c.id(), p, amount, from);
        }
        return new PresetResult(from, created, completed, existing, incomplete, warnings);
    }

    private void addActiveVersion(UUID componentId, Preset p, BigDecimal amount, LocalDate from) {
        FlagsInput flags = new FlagsInput(PitTreatment.PARTIAL_EXEMPT.name(), p.capKey(),
                p.companyPolicy() ? amount : null, p.capPeriod().name(), null, null, null, null, null, null, null,
                null, null, null, null, null);
        VersionView v = catalogue.createVersion(componentId, new VersionInput(from, null, "MANUAL", null, null, null,
                null, null, null, null, null, flags));
        catalogue.activate(componentId, v.id(), v.version(), false);
    }

    private static List<String> companyCodes() {
        return PitPresets.ALL.stream().filter(Preset::companyPolicy).map(Preset::code).toList();
    }
}
