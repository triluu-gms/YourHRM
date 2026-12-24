package vn.yourhrm.payroll.internal.application.template;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.ComponentView;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.FlagsInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionInput;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService.VersionView;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService.PresetRequest;
import vn.yourhrm.payroll.internal.application.component.ComponentPresetService.PresetResult;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService;
import vn.yourhrm.payroll.internal.application.gl.GlMappingService.MappingInput;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.CriteriaView;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.LineInput;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.StructureInput;
import vn.yourhrm.payroll.internal.application.structure.SalaryStructureService.StructureView;
import vn.yourhrm.payroll.internal.domain.template.VnStarterTemplate;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.template.StarterTemplateStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Applies the Vietnamese starter template ({@link VnStarterTemplate}, BR-PAY-011) to the tenant through the public
 * operations of the catalogue, the structures and the GL mappings, so every rule of those applies. <b>Idempotent</b>:
 * each item is matched by its code (a component, a structure) or by component x cost category x legal entity in force
 * (a GL mapping); what exists is never changed and is listed as {@code existing}. Applying again after the tenant
 * changed or deleted something only adds what is missing.
 *
 * <ul>
 * <li>Components: the partially PIT-exempt presets (via {@link ComponentPresetService}) and the template's
 * allowances, bonuses and deductions, each with an ACTIVE version from {@code validFrom}.</li>
 * <li>Structures VN_OFFICE / VN_FACTORY by employee category (OFFICE / FACTORY) of the legal entity, created DRAFT
 * with their lines, for the tenant to review and activate.</li>
 * <li>GL mappings of the chosen chart (TT99 default, TT200 or TT133; PAY-P2-05) for the legal entity, when one is given.</li>
 * </ul>
 * Needs {@code pay.template.apply}; the GL mappings also need {@code pay.gl.update} on the legal entity. Each
 * application is kept ({@code pay.starter_template_application}).
 */
@Service
public class StarterTemplateService {

    public record ApplyRequest(LocalDate validFrom, UUID legalEntityId, String chartOfAccounts) {
    }

    public record Section(List<String> created, List<String> existing) {
    }

    public record ApplyResult(UUID id, String templateCode, String templateVersion, LocalDate validFrom,
            UUID legalEntityId, String chartOfAccounts, Section components, Section structures, Section glMappings,
            List<String> warnings) {
    }

    public record TemplateView(String code, String version, List<VnStarterTemplate.Component> components,
            List<VnStarterTemplate.Structure> structures, Map<String, List<VnStarterTemplate.Mapping>> glMappings) {
    }

    private final ComponentCatalogueService catalogue;
    private final ComponentPresetService presets;
    private final SalaryStructureService structures;
    private final GlMappingService gl;
    private final StarterTemplateStore store;
    private final BusinessClock clock;

    StarterTemplateService(ComponentCatalogueService catalogue, ComponentPresetService presets,
            SalaryStructureService structures, GlMappingService gl, StarterTemplateStore store, BusinessClock clock) {
        this.catalogue = catalogue;
        this.presets = presets;
        this.structures = structures;
        this.gl = gl;
        this.store = store;
        this.clock = clock;
    }

    /** The template content, for the preview before applying. */
    public TemplateView template() {
        Map<String, List<VnStarterTemplate.Mapping>> maps = new LinkedHashMap<>();
        VnStarterTemplate.CHARTS.forEach(c -> maps.put(c, VnStarterTemplate.mappings(c)));
        return new TemplateView(VnStarterTemplate.CODE, VnStarterTemplate.VERSION, VnStarterTemplate.COMPONENTS,
                VnStarterTemplate.STRUCTURES, maps);
    }

    @PayTransactional(readOnly = true)
    public List<Map<String, Object>> applications() {
        return store.applications();
    }

    @PayTransactional
    public ApplyResult apply(ApplyRequest in) {
        LocalDate from = in != null && in.validFrom() != null ? in.validFrom() : clock.today().withDayOfMonth(1);
        UUID le = in == null ? null : in.legalEntityId();
        String chart = in == null || in.chartOfAccounts() == null || in.chartOfAccounts().isBlank()
                ? VnStarterTemplate.DEFAULT_CHART
                : in.chartOfAccounts().strip().toUpperCase(Locale.ROOT);
        if (!VnStarterTemplate.CHARTS.contains(chart)) {
            throw ApiException.unprocessable("invalid-chart-of-accounts", "The chart of accounts is one of "
                    + VnStarterTemplate.CHARTS);
        }
        List<String> warnings = new ArrayList<>();

        // components: presets first (meal, uniform, housing ...), then the template's own
        PresetResult p = presets.createMissing(new PresetRequest(from, null));
        List<String> created = new ArrayList<>(p.created());
        List<String> existing = new ArrayList<>(p.existing());
        warnings.addAll(p.warnings());
        p.incomplete().forEach(i -> warnings.add(i.code() + ": " + i.reason()));
        Map<String, ComponentView> have = catalogue.list(null, null).stream()
                .collect(Collectors.toMap(ComponentView::code, c -> c, (a, b) -> a));
        for (VnStarterTemplate.Component c : VnStarterTemplate.COMPONENTS) {
            if (have.containsKey(c.code())) {
                existing.add(c.code());
                continue;
            }
            ComponentView v = catalogue.create(new ComponentInput(c.code(), c.nameVi(), c.nameEn(), c.type(),
                    c.contractAllowance()));
            FlagsInput flags = new FlagsInput(null, null, null, null, c.siBasis(), null, null, null, null, null,
                    null, null, null, null, null, null);
            VersionView ver = catalogue.createVersion(v.id(), new VersionInput(from, null, c.calcMethod(), null, null,
                    null, null, null, c.payslipGroup(), c.displayOrder(), null, flags));
            catalogue.activate(v.id(), ver.id(), ver.version(), false);
            have.put(c.code(), v);
            created.add(c.code());
        }
        Section components = new Section(created, existing);

        // structures (DRAFT), by employee category of the legal entity
        Map<String, StructureView> haveStructures = structures.list(null).stream()
                .collect(Collectors.toMap(s -> s.code().toUpperCase(Locale.ROOT), s -> s, (a, b) -> a));
        List<String> sCreated = new ArrayList<>();
        List<String> sExisting = new ArrayList<>();
        for (VnStarterTemplate.Structure s : VnStarterTemplate.STRUCTURES) {
            if (haveStructures.containsKey(s.code())) {
                sExisting.add(s.code());
                continue;
            }
            StructureView v = structures.create(new StructureInput(s.code(), s.nameVi(),
                    new CriteriaView(le, null, s.employeeCategoryCode(), null, null, null), null, from, null));
            List<LineInput> lines = new ArrayList<>();
            int order = 1;
            for (String code : s.components()) {
                ComponentView c = have.get(code);
                if (c == null || !"ACTIVE".equals(c.status())) {
                    warnings.add("Structure " + s.code() + ": component " + code + " is not ACTIVE; left out");
                    continue;
                }
                lines.add(new LineInput(c.id(), null, null, order++, false));
            }
            structures.replaceLines(v.id(), lines, v.version());
            sCreated.add(s.code());
        }
        Section structureSection = new Section(sCreated, sExisting);

        // GL mappings of the chart for the legal entity
        List<String> gCreated = new ArrayList<>();
        List<String> gExisting = new ArrayList<>();
        if (le == null) {
            warnings.add("No legal entity given: GL mappings not created");
        } else {
            for (VnStarterTemplate.Mapping m : VnStarterTemplate.mappings(chart)) {
                String key = m.componentCode() + "/" + m.costCategory();
                boolean mapped = gl.list(le, m.componentCode(), from).stream()
                        .anyMatch(x -> le.equals(x.legalEntityId()) && m.costCategory().equals(x.costCategory()));
                if (mapped) {
                    gExisting.add(key);
                    continue;
                }
                if (!have.containsKey(m.componentCode()) && !isKernel(m.componentCode())) {
                    warnings.add("GL " + key + ": no such component; left out");
                    continue;
                }
                gl.create(new MappingInput(le, m.componentCode(), m.costCategory(), chart, m.debitAccount(),
                        m.creditAccount(), null, from, null));
                gCreated.add(key);
            }
        }
        Section glSection = new Section(gCreated, gExisting);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("components", components);
        result.put("structures", structureSection);
        result.put("glMappings", glSection);
        result.put("warnings", warnings);
        UUID id = store.insert(VnStarterTemplate.CODE, VnStarterTemplate.VERSION, le, le == null ? null : chart, from,
                result);
        return new ApplyResult(id, VnStarterTemplate.CODE, VnStarterTemplate.VERSION, from, le,
                le == null ? null : chart, components, structureSection, glSection, warnings);
    }

    private static boolean isKernel(String code) {
        return !code.startsWith("ALW_") && !code.startsWith("BONUS_") && !code.startsWith("DED_");
    }
}
