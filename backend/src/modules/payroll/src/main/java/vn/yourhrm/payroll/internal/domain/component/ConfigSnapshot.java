package vn.yourhrm.payroll.internal.domain.component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The component part of the "compiled configuration version" a payroll run is bound to (BR-PAY-004/072, US-PAY-011;
 * stored by run orchestration in {@code pay.run_config_snapshot.payload}, deduplicated by {@code config_sha256}). Pure
 * and deterministic: the same catalogue and period give the same payload and hash; any change of a resolved version
 * (amount, flag, rounding, payslip setting, dates) or of a component header gives another hash.
 *
 * <p>Resolution: every ACTIVE version that overlaps the period, i.e. the version in force on each day of it (two or
 * more per component when the terms change mid-period, BR-PAY-024 segments); components with no version in the period
 * are left out. For FORMULA versions, the PUBLISHED formula versions overlapping the period are added (expression text
 * and hash; compilation is US-PAY-006).
 *
 * <p>Payload ({@link #FORMAT}), canonical per {@link CanonicalJson}:
 *
 * <pre>
 * { "format": "pay.component-config/2",
 *   "components": [ { "id", "code", "nameVi", "nameEn", "type", "contractAllowance", "system", "status",
 *                     "versions": [ { "id", "validFrom", "validTo", "calcMethod", "formulaId", "defaultAmount",
 *                                     "currencyCode", "rounding": { "mode", "unit" },
 *                                     "payslip": { "group", "displayOrder", "show" },
 *                                     "flags": { "pit": {...}, "bases": {...}, "proration": {...},
 *                                                "grossNet": {...} } } ] } ],
 *   "formulas": [ { "id", "code", "versions": [ { "id", "versionNo", "validFrom", "validTo", "expression",
 *                                                 "expressionSha256", "languageVersion" } ] } ],
 *   "lookupTables": [ { "id", "code", "kind", "keyTypes", "valueType",
 *                       "versions": [ { "id", "versionNo", "validFrom", "validTo", "rowsSha256",
 *                                       "rows": [ { "keys", "value" } | { "from", "to", "rate", "fixed" } ] } ] } ] }
 * </pre>
 *
 * Components are ordered by code, versions by start date, formulas by code, lookup tables by code. The period itself is
 * NOT in the payload, so consecutive periods with the same versions share one snapshot (dedup, DESIGN §8 M6); version
 * dates are. The lookup tables are the PUBLISHED versions, rows included, of the tables the snapshot's formulas
 * reference (US-PAY-004): the run reads its tables from here, never from the live tables.
 *
 * <p>Format history: {@code /1} components and formulas; {@code /2} (2026-12-01) adds {@code lookupTables}.
 */
public final class ConfigSnapshot {

    public static final String FORMAT = "pay.component-config/2";

    /** A component header as resolved. */
    public record Component(UUID id, String code, String nameVi, String nameEn, ComponentType type,
            boolean contractAllowance, boolean system, String status) {
    }

    /** An ACTIVE component version. */
    public record Version(UUID id, UUID componentId, VersionSpec spec) {
    }

    /** A PUBLISHED formula version. */
    public record FormulaVersion(UUID id, UUID formulaId, String formulaCode, int versionNo, EffectivePeriod period,
            String expression, String expressionSha256, String languageVersion) {
    }

    /** The payload (canonical tree), its canonical text and hash, and what it holds. */
    public record Built(Map<String, Object> payload, String canonicalJson, String sha256, int componentCount,
            int versionCount) {
    }

    private ConfigSnapshot() {
    }

    /**
     * Resolves {@code activeVersions} of {@code components} for {@code period} into the canonical payload and its
     * SHA-256. Inputs may come in any order; versions of unknown components and versions outside the period are
     * ignored.
     */
    public static Built build(EffectivePeriod period, List<Component> components, List<Version> activeVersions,
            List<FormulaVersion> formulaVersions) {
        return build(period, components, activeVersions, formulaVersions, List.of());
    }

    /** A PUBLISHED lookup table version with its canonical rows ({@code LookupRules.canonical}). */
    public record LookupVersion(UUID id, UUID tableId, String tableCode, String kind, List<String> keyTypes,
            String valueType, int versionNo, EffectivePeriod period, String rowsSha256,
            List<Map<String, Object>> rows) {
    }

    /** As {@link #build(EffectivePeriod, List, List, List)}, with the lookup table versions to embed. */
    public static Built build(EffectivePeriod period, List<Component> components, List<Version> activeVersions,
            List<FormulaVersion> formulaVersions, List<LookupVersion> lookupVersions) {
        Map<UUID, List<Version>> byComponent = activeVersions.stream()
                .filter(v -> v.spec().period().overlaps(period))
                .collect(Collectors.groupingBy(Version::componentId));
        List<Map<String, Object>> comps = new ArrayList<>();
        int versionCount = 0;
        Set<UUID> formulaIds = new HashSet<>();
        for (Component c : components.stream().sorted(Comparator.comparing(Component::code)).toList()) {
            List<Version> versions = byComponent.getOrDefault(c.id(), List.of()).stream()
                    .sorted(Comparator.comparing((Version v) -> v.spec().period().validFrom())
                            .thenComparing(v -> v.id().toString()))
                    .toList();
            if (versions.isEmpty()) {
                continue;
            }
            versionCount += versions.size();
            versions.stream().map(v -> v.spec().calc().formulaId()).filter(Objects::nonNull).forEach(formulaIds::add);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id());
            m.put("code", c.code());
            m.put("nameVi", c.nameVi());
            m.put("nameEn", c.nameEn());
            m.put("type", c.type());
            m.put("contractAllowance", c.contractAllowance());
            m.put("system", c.system());
            m.put("status", c.status());
            m.put("versions", versions.stream().map(ConfigSnapshot::version).toList());
            comps.add(m);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("format", FORMAT);
        payload.put("components", comps);
        payload.put("formulas", formulas(period, formulaIds, formulaVersions));
        payload.put("lookupTables", lookupTables(period, lookupVersions));
        @SuppressWarnings("unchecked")
        Map<String, Object> canonical = (Map<String, Object>) CanonicalJson.normalise(payload);
        String text = CanonicalJson.write(canonical);
        return new Built(canonical, text, CanonicalJson.sha256Hex(text), comps.size(), versionCount);
    }

    private static List<Map<String, Object>> formulas(EffectivePeriod period, Set<UUID> referenced,
            List<FormulaVersion> all) {
        Map<UUID, List<FormulaVersion>> byFormula = all.stream()
                .filter(f -> referenced.contains(f.formulaId()) && f.period().overlaps(period))
                .collect(Collectors.groupingBy(FormulaVersion::formulaId));
        return byFormula.values().stream()
                .map(list -> list.stream().sorted(Comparator.comparing((FormulaVersion f) -> f.period().validFrom())
                        .thenComparing(FormulaVersion::versionNo)).toList())
                .sorted(Comparator.comparing((List<FormulaVersion> l) -> l.getFirst().formulaCode()))
                .map(ConfigSnapshot::formula)
                .toList();
    }

    private static List<Map<String, Object>> lookupTables(EffectivePeriod period, List<LookupVersion> all) {
        Map<UUID, List<LookupVersion>> byTable = all.stream().filter(v -> v.period().overlaps(period))
                .collect(Collectors.groupingBy(LookupVersion::tableId));
        return byTable.values().stream()
                .map(list -> list.stream().sorted(Comparator.comparing((LookupVersion v) -> v.period().validFrom())
                        .thenComparing(LookupVersion::versionNo)).toList())
                .sorted(Comparator.comparing((List<LookupVersion> l) -> l.getFirst().tableCode()))
                .map(versions -> {
                    LookupVersion first = versions.getFirst();
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", first.tableId());
                    m.put("code", first.tableCode());
                    m.put("kind", first.kind());
                    m.put("keyTypes", first.keyTypes());
                    m.put("valueType", first.valueType());
                    m.put("versions", versions.stream().map(v -> {
                        Map<String, Object> vm = new LinkedHashMap<>();
                        vm.put("id", v.id());
                        vm.put("versionNo", v.versionNo());
                        vm.put("validFrom", v.period().validFrom());
                        vm.put("validTo", v.period().validTo());
                        vm.put("rowsSha256", v.rowsSha256());
                        vm.put("rows", v.rows());
                        return vm;
                    }).toList());
                    return m;
                })
                .toList();
    }

    private static Map<String, Object> formula(List<FormulaVersion> versions) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", versions.getFirst().formulaId());
        m.put("code", versions.getFirst().formulaCode());
        m.put("versions", versions.stream().map(f -> {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("id", f.id());
            v.put("versionNo", f.versionNo());
            v.put("validFrom", f.period().validFrom());
            v.put("validTo", f.period().validTo());
            v.put("expression", f.expression());
            v.put("expressionSha256", f.expressionSha256());
            v.put("languageVersion", f.languageVersion());
            return v;
        }).toList());
        return m;
    }

    private static Map<String, Object> version(Version v) {
        VersionSpec s = v.spec();
        CalcSettings c = s.calc();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", v.id());
        m.put("validFrom", s.period().validFrom());
        m.put("validTo", s.period().validTo());
        m.put("calcMethod", c.method());
        m.put("formulaId", c.formulaId());
        m.put("defaultAmount", c.defaultAmount());
        m.put("currencyCode", c.currencyCode());
        m.put("rounding", map("mode", c.rounding().mode(), "unit", c.rounding().unit()));
        m.put("payslip", map("group", s.payslip().group(), "displayOrder", s.payslip().displayOrder(), "show",
                s.payslip().show()));
        TreatmentFlags f = s.flags();
        Map<String, Object> flags = new LinkedHashMap<>();
        flags.put("pit", map("treatment", f.pit().treatment(), "capParamKey", f.pit().capParamKey(), "capAmount",
                f.pit().capAmount(), "capPeriod", f.pit().capPeriod()));
        var b = f.bases();
        flags.put("bases", map("si", b.si(), "tradeUnion", b.tradeUnion(), "thirteenthMonth", b.thirteenthMonth(),
                "leavePay", b.leavePay(), "severance", b.severance(), "otRate", b.otRate()));
        var p = f.proration();
        flags.put("proration", map("prorated", p.prorated(), "basis", p.basis(), "nonProratedRule",
                p.nonProratedRule(), "thresholdDays", p.thresholdDays()));
        flags.put("grossNet", map("scope", f.grossNet().scope(), "netGuaranteed", f.grossNet().netGuaranteed()));
        m.put("flags", flags);
        return m;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
