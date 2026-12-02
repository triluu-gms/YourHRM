package vn.yourhrm.payroll.internal.application.formula;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.formula.ComponentGraph;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.payroll.internal.domain.formula.PayrollCatalog;
import vn.yourhrm.payroll.internal.domain.formula.PayrollFunctions;
import vn.yourhrm.payroll.internal.domain.formula.YtdCodes;
import vn.yourhrm.payroll.internal.domain.lookup.LookupTableDef;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.ComponentRow;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.VersionRow;
import vn.yourhrm.payroll.internal.infra.formula.FormulaStore;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.expression.FunctionDef;
import vn.yourhrm.shared.expression.Yfl;

/**
 * Backend of the formula field (US-PAY-007; syntax highlighting, trial mode and version diff are BR-PAY-006, P2): the
 * autocomplete catalogue of everything a formula may reference, and the dependencies of a component on a date.
 * {@link FormulaService#validate} checks a text.
 */
@Service
public class FormulaAuthoringService {

    public record FunctionEntry(String name, String signature, String descriptionVi, String descriptionEn,
            String example, String since) {
    }

    public record ComponentEntry(String code, String nameVi, String nameEn, String type, String status) {
    }

    public record ParamEntry(String key, String type) {
    }

    public record AttributeEntry(String code, String type, boolean required, String labelVi, String labelEn) {
    }

    /** A table {@code LOOKUP} (source LOOKUP_TABLE or PAY_SCALE) or {@code BRACKET} (BANDS) can read. */
    public record TableEntry(String code, String name, String function, String source, List<String> keyTypes,
            String valueType) {
    }

    /**
     * What a formula may reference as of a date, filtered by an optional prefix (case-insensitive on names and
     * codes). {@code bareCodes} tells the editor that a component code alone means {@code ELEMENT("CODE")}.
     */
    public record Catalogue(String languageVersion, LocalDate asOf, boolean bareCodes, List<FunctionEntry> functions,
            List<ComponentEntry> components, List<ParamEntry> params, List<String> attendance,
            List<AttributeEntry> employeeAttributes, List<String> ytd, List<TableEntry> tables) {
    }

    /** The formula a component uses on a date. */
    public record FormulaInForce(UUID formulaId, String formulaCode, UUID versionId, Integer versionNo,
            List<String> dependencies) {
    }

    /**
     * The dependencies of a component on a date (US-PAY-007: "display the dependency list"): its formula and what
     * that formula references, and the components on both sides of it in the component graph of that day.
     */
    public record Dependencies(String component, LocalDate asOf, String calcMethod, FormulaInForce formula,
            List<String> dependsOn, List<String> dependsOnTransitive, List<String> usedBy,
            List<String> usedByTransitive) {
    }

    private final ComponentStore components;
    private final LookupStore lookups;
    private final FormulaStore formulas;
    private final PayrollCatalogService catalogs;
    private final FormulaGraphService graph;
    private final ObjectProvider<LegalParameters> legalParameters;

    public FormulaAuthoringService(ComponentStore components, LookupStore lookups, FormulaStore formulas,
            PayrollCatalogService catalogs, FormulaGraphService graph,
            ObjectProvider<LegalParameters> legalParameters) {
        this.components = components;
        this.lookups = lookups;
        this.formulas = formulas;
        this.catalogs = catalogs;
        this.graph = graph;
        this.legalParameters = legalParameters;
    }

    @PayTransactional(readOnly = true)
    public Catalogue catalogue(LocalDate asOf, String prefix) {
        if (asOf == null) {
            throw ApiException.unprocessable("date-required", "The date (asOf) is required");
        }
        String p = prefix == null ? "" : prefix.strip().toUpperCase(Locale.ROOT);
        Predicate<String> match = s -> s != null && s.toUpperCase(Locale.ROOT).startsWith(p);

        List<FunctionEntry> functions = PayrollFunctions.SET.functions().stream()
                .filter(f -> match.test(f.name()))
                .sorted((a, b) -> a.name().compareTo(b.name()))
                .map(FormulaAuthoringService::entry).toList();
        List<ComponentEntry> comps = components.components(null, null).stream()
                .filter(c -> match.test(c.data().code()) || match.test(c.data().nameVi()))
                .map(c -> new ComponentEntry(c.data().code(), c.data().nameVi(), c.data().nameEn(),
                        c.data().type().name(), c.status()))
                .toList();
        List<ParamEntry> params = new ArrayList<>();
        LegalParameters lps = legalParameters.getIfAvailable();
        if (lps != null) {
            for (String key : lps.keys(LegalParameters.Scope.tenant(), asOf)) {
                if (match.test(key)) {
                    lps.value(key, LegalParameters.Scope.tenant(), asOf)
                            .flatMap(v -> PayrollCatalog.paramType(v.value()))
                            .ifPresent(t -> params.add(new ParamEntry(key, t.name())));
                }
            }
        }
        List<String> attendance = catalogs.attendanceCategories().stream().filter(match).toList();
        List<AttributeEntry> attributes = Arrays.stream(EmployeeAttribute.values())
                .filter(a -> match.test(a.code()))
                .map(a -> new AttributeEntry(a.code(), a.type().name(), a.required(), a.labelVi(), a.labelEn()))
                .toList();
        List<String> ytd = YtdCodes.TOTALS.stream().filter(match).sorted().toList();
        List<TableEntry> tables = new ArrayList<>();
        lookups.tables("ACTIVE").stream().filter(t -> match.test(t.def().code()) || match.test(t.def().nameVi()))
                .forEach(t -> {
                    LookupTableDef d = t.def();
                    boolean keyed = d.kind() == LookupTableDef.Kind.KEYED;
                    tables.add(new TableEntry(d.code(), d.nameVi(), keyed ? "LOOKUP" : "BRACKET",
                            keyed ? "LOOKUP_TABLE" : "BANDS", d.keyTypes().stream().map(Enum::name).toList(),
                            d.valueType().name()));
                });
        lookups.payScaleCodes().stream().filter(match).forEach(code -> tables.add(new TableEntry(code, null,
                "LOOKUP", "PAY_SCALE", List.of("TEXT", "TEXT"), "DECIMAL")));
        tables.sort((a, b) -> a.code().compareTo(b.code()));
        return new Catalogue(Yfl.LANGUAGE_VERSION, asOf, true, functions, comps, params, attendance, attributes, ytd,
                tables);
    }

    @PayTransactional(readOnly = true)
    public Dependencies dependencies(UUID componentId, LocalDate asOf) {
        if (asOf == null) {
            throw ApiException.unprocessable("date-required", "The date (asOf) is required");
        }
        ComponentRow c = components.component(componentId)
                .orElseThrow(() -> ApiException.notFound("Pay component", componentId));
        String code = c.data().code();
        List<VersionRow> active = components.activeVersions(componentId);
        Optional<VersionRow> inForce = VersionTimeline.inForce(active.stream().map(VersionRow::dated).toList(), asOf)
                .flatMap(d -> active.stream().filter(v -> v.id().equals(d.id())).findFirst());
        String method = inForce.map(v -> v.spec().calc().method().name()).orElse(null);
        FormulaInForce formula = inForce.map(v -> v.spec().calc().formulaId()).map(fid -> formulaInForce(fid, asOf))
                .orElse(null);
        ComponentGraph g = graph.graph(EffectivePeriod.ofDay(asOf), null);
        return new Dependencies(code, asOf, method, formula, List.copyOf(g.dependenciesOf(code)),
                List.copyOf(g.transitiveDependenciesOf(code)), List.copyOf(g.directDependentsOf(code)),
                List.copyOf(g.dependentsOf(code)));
    }

    private FormulaInForce formulaInForce(UUID formulaId, LocalDate asOf) {
        var f = formulas.formula(formulaId).orElse(null);
        if (f == null) {
            return null;
        }
        return formulas.versions(formulaId).stream()
                .filter(v -> "PUBLISHED".equals(v.status()) && v.period().contains(asOf)).findFirst()
                .map(v -> new FormulaInForce(f.id(), f.code(), v.id(), v.versionNo(), v.dependencies()))
                .orElse(new FormulaInForce(f.id(), f.code(), null, null, List.of()));
    }

    static FunctionEntry entry(FunctionDef f) {
        return new FunctionEntry(f.name(), f.doc().signature(), f.doc().vi(), f.doc().en(), f.doc().example(),
                f.since());
    }
}
