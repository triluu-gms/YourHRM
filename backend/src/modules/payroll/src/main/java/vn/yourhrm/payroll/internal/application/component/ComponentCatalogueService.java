package vn.yourhrm.payroll.internal.application.component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.CompensationCatalogueChanged;
import vn.yourhrm.payroll.internal.application.formula.FormulaGraphService;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.payroll.internal.domain.component.ApprovedRunGuard;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.payroll.internal.domain.component.ComponentType;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.LockedFlags;
import vn.yourhrm.payroll.internal.domain.component.RunUsage;
import vn.yourhrm.payroll.internal.domain.component.TreatmentFlags;
import vn.yourhrm.payroll.internal.domain.component.TreatmentRules;
import vn.yourhrm.payroll.internal.domain.component.VersionRules;
import vn.yourhrm.payroll.internal.domain.component.VersionSpec;
import vn.yourhrm.payroll.internal.domain.component.VersionStatus;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.ActivationPlan;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.ComponentData;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.ComponentRow;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.VersionRow;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore.VersionStamps;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore.VersionUsage;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The pay component catalogue of a tenant (BR-PAY-001, US-PAY-009) with its effective-dated versions (BR-PAY-004,
 * Pattern A), per-component rounding (BR-PAY-012) and the independent PIT / SI / basis flags of each version
 * (BR-PAY-002, US-PAY-010; rules in {@code TreatmentRules}).
 *
 * <ul>
 * <li>A component has a stable code (never changed after creation), Vietnamese / English names, a type, the
 * contract-allowance flag (may be entered in People salary records, IF-PAY-P-01) and a status ACTIVE / INACTIVE.
 * Engine-owned components ({@code is_system}) cannot be deactivated nor change type. There is no delete: results,
 * inputs and GL mappings refer to components.
 * <li>A version is created as DRAFT; a DRAFT can be changed or deleted. Activation checks that no other ACTIVE version
 * overlaps (409 {@code component-version-overlap} naming the conflicting versions); with {@code closeOpenEnded} an
 * ACTIVE version that started earlier and is open-ended, or ends where the new one ends, is ended on the new start
 * date instead. ACTIVE versions are never edited: every change is a new version with its own start date (BR-PAY-004,
 * US-PAY-011), most simply through {@link #supersede} (a DRAFT copy of the version in force, starting on the change
 * date, then edited and activated). ACTIVE versions can be retired.
 * <li>Lifecycle of a version: {@code DRAFT -> ACTIVE -> RETIRED}; a DRAFT may also be deleted. An ACTIVE version's
 * period only changes by being ended when a successor is activated.
 * <li>Approved runs are never altered (US-PAY-011): retiring, deleting or ending a version is refused with 409
 * {@code version-used-by-approved-run} when the config snapshot of a submitted or approved run used the version on a
 * day the change would take away (rule in {@link ApprovedRunGuard}); the type of a component such a run used cannot
 * change ({@code component-used-by-approved-run}).
 * </ul>
 *
 * Every change is row-audited by the database (BR-PAY-121).
 */
@Service
public class ComponentCatalogueService {

    public record ComponentInput(String code, String nameVi, String nameEn, String type, Boolean contractAllowance) {
    }

    public record ComponentView(UUID id, String code, String nameVi, String nameEn, String type,
            boolean contractAllowance, boolean system, String status, int version) {
    }

    /**
     * A version as entered. {@code flags} (BR-PAY-002) may be {@code null}, and so may each of its values: an omitted
     * value takes the DDL default.
     */
    public record VersionInput(LocalDate validFrom, LocalDate validTo, String calcMethod, UUID formulaId,
            BigDecimal defaultAmount, String currencyCode, String roundingMode, BigDecimal roundingUnit,
            String payslipGroup, Integer displayOrder, Boolean showOnPayslip, FlagsInput flags) {
    }

    /**
     * The independent flags of a version as entered (BR-PAY-002, US-PAY-010), one value per
     * {@code pay.component_version} column. Defaults: TAXABLE, gross/net scope BOTH, every boolean false.
     */
    public record FlagsInput(String pitTreatment, String pitCapParamKey, BigDecimal pitCapAmount,
            String pitCapPeriod, Boolean siBasis, Boolean tuBasis, Boolean prorated, String prorationBasis,
            String nonProratedRule, BigDecimal nonProratedThresholdDays, String grossNetScope, Boolean netGuaranteed,
            Boolean thirteenthMonthBasis, Boolean leavePayBasis, Boolean severanceBasis, Boolean otRateBasis) {

        static final FlagsInput NONE = new FlagsInput(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    /** A version as shown, with its flags. */
    public record VersionView(UUID id, UUID componentId, LocalDate validFrom, LocalDate validTo, String calcMethod,
            UUID formulaId, BigDecimal defaultAmount, String currencyCode, String roundingMode,
            BigDecimal roundingUnit, String payslipGroup, int displayOrder, boolean showOnPayslip, FlagsView flags,
            String status, int version) {
    }

    /** The flags of a version as shown (same names as {@link FlagsInput}; every value resolved). */
    public record FlagsView(String pitTreatment, String pitCapParamKey, BigDecimal pitCapAmount, String pitCapPeriod,
            boolean siBasis, boolean tuBasis, boolean prorated, String prorationBasis, String nonProratedRule,
            BigDecimal nonProratedThresholdDays, String grossNetScope, boolean netGuaranteed,
            boolean thirteenthMonthBasis, boolean leavePayBasis, boolean severanceBasis, boolean otRateBasis) {
    }

    /** An activated version plus the version it ended, if any. */
    public record ActivationResult(VersionView activated, VersionView ended) {
    }

    /** A submitted / approved payroll run that used a version; its pay period is {@code [periodFrom, periodTo)}. */
    public record RunUsageView(UUID runId, String runNo, String status, LocalDate periodFrom, LocalDate periodTo) {
    }

    /**
     * One version in the history of a component: the version, its neighbours on the ACTIVE timeline (the version it
     * took over from and the one that took over from it), for a DRAFT the ACTIVE version its activation with
     * {@code closeOpenEnded} would end, who created / last changed it, and the protected runs that used it
     * ({@code inUse}: its dates and content are frozen for those runs).
     */
    public record HistoryEntry(VersionView version, UUID predecessorId, UUID successorId, UUID endsOnActivation,
            Instant createdAt, UUID createdBy, Instant updatedAt, UUID updatedBy, boolean inUse,
            List<RunUsageView> usedBy) {
    }

    /** A component with its version in force on a date ({@code null} when none). */
    public record CatalogueEntry(ComponentView component, VersionView version) {
    }

    private final ComponentStore store;
    private final ConfigUsageStore usageStore;
    private final FormulaGraphService formulaGraph;
    private final PayOutbox outbox;

    public ComponentCatalogueService(ComponentStore store, ConfigUsageStore usageStore,
            FormulaGraphService formulaGraph, PayOutbox outbox) {
        this.store = store;
        this.usageStore = usageStore;
        this.formulaGraph = formulaGraph;
        this.outbox = outbox;
    }

    /** {@code pay.CompensationCatalogueChanged} for a component (US-PAY-016, IF-PAY-P-01); codes and dates only. */
    private void changed(ComponentRow c, String change, LocalDate effectiveFrom) {
        outbox.publish(new CompensationCatalogueChanged(TenantContext.current().tenantId(), "COMPONENT", change,
                c.id(), c.data().code(), null, null, null, effectiveFrom));
    }

    // ============================================================================================ components

    @PayTransactional(readOnly = true)
    public List<ComponentView> list(String type, String status) {
        ComponentType t = type == null || type.isBlank() ? null : ComponentType.parse(type);
        String st = status == null || status.isBlank() ? null : ComponentRules.status(status, null);
        return store.components(t, st).stream().map(ComponentCatalogueService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public ComponentView get(UUID id) {
        return view(load(id));
    }

    @PayTransactional
    public ComponentView create(ComponentInput in) {
        ComponentData data = new ComponentData(ComponentRules.code(in.code()), ComponentRules.nameVi(in.nameVi()),
                ComponentRules.nameEn(in.nameEn()), ComponentType.parse(in.type()),
                Boolean.TRUE.equals(in.contractAllowance()));
        ComponentRow created = load(store.insertComponent(data));
        changed(created, "CREATED", null);
        return view(created);
    }

    /**
     * Changes names, type, contract-allowance flag and (when given) status. The code cannot change: a different code
     * in the input is refused ({@code component-code-immutable}); an empty one keeps it. A new type must suit the
     * flags of every DRAFT and ACTIVE version (409 {@code component-type-conflicts-with-flags}, naming them).
     */
    @PayTransactional
    public ComponentView update(UUID id, ComponentInput in, String status, int version) {
        ComponentRow current = lock(id); // serialises a type change with version writes (flags vs type)
        if (in.code() != null && !in.code().isBlank()
                && !current.data().code().equals(ComponentRules.code(in.code()))) {
            throw ApiException.conflict("component-code-immutable",
                    "The code of a pay component never changes (" + current.data().code() + ")");
        }
        ComponentType type = ComponentType.parse(in.type());
        String st = ComponentRules.status(status, current.status());
        if (current.system()) {
            if (type != current.data().type()) {
                throw systemProtected(current, "its type cannot change");
            }
            if (!"ACTIVE".equals(st)) {
                throw systemProtected(current, "it cannot be deactivated");
            }
        }
        if (type != current.data().type()) {
            checkTypeAgainstVersions(current, type);
            List<VersionUsage> used = usageStore.usages(id, null);
            if (!used.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "component-used-by-approved-run", "Pay component "
                        + current.data().code() + " was used by " + runCount(used)
                        + " submitted or approved payroll run(s); its type cannot change (create a new component)",
                        Map.of("runs", used.stream().map(VersionUsage::usage).distinct()
                                .map(ComponentCatalogueService::usageView).toList()));
            }
        }
        ComponentData data = new ComponentData(current.data().code(), ComponentRules.nameVi(in.nameVi()),
                ComponentRules.nameEn(in.nameEn()), type,
                in.contractAllowance() == null ? current.data().contractAllowance() : in.contractAllowance());
        if (!store.updateComponent(id, data, st, version)) {
            throw stale("pay component");
        }
        ComponentRow saved = load(id);
        changed(saved, "ACTIVE".equals(st) ? "CHANGED" : "DEACTIVATED", null);
        return view(saved);
    }

    /** ACTIVE / INACTIVE; an inactive component is kept with its versions but not offered for new use. */
    @PayTransactional
    public ComponentView setStatus(UUID id, String status, int version) {
        ComponentRow current = load(id);
        String st = ComponentRules.status(status, null);
        if (current.system() && !"ACTIVE".equals(st)) {
            throw systemProtected(current, "it cannot be deactivated");
        }
        if (!store.updateComponent(id, current.data(), st, version)) {
            throw stale("pay component");
        }
        ComponentRow saved = load(id);
        changed(saved, "ACTIVE".equals(st) ? "CHANGED" : "DEACTIVATED", null);
        return view(saved);
    }

    // ============================================================================================ versions

    @PayTransactional(readOnly = true)
    public List<VersionView> versions(UUID componentId) {
        load(componentId);
        return store.versions(componentId).stream().map(ComponentCatalogueService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public VersionView version(UUID componentId, UUID versionId) {
        return view(loadVersion(componentId, versionId));
    }

    /**
     * The catalogue as of {@code date}: every component (by code) with the ACTIVE version in force that day, or no
     * version.
     */
    @PayTransactional(readOnly = true)
    public List<CatalogueEntry> asOf(LocalDate date) {
        if (date == null) {
            throw ApiException.unprocessable("date-required", "The date is required");
        }
        Map<UUID, VersionRow> inForce = store.activeVersionsOverlapping(EffectivePeriod.ofDay(date)).stream()
                .collect(Collectors.toMap(VersionRow::componentId, Function.identity()));
        return store.components(null, null).stream()
                .map(c -> new CatalogueEntry(view(c),
                        inForce.containsKey(c.id()) ? view(inForce.get(c.id())) : null))
                .toList();
    }

    /**
     * The version history of a component (BR-PAY-004): every version by start date with its timeline neighbours,
     * stamps and the protected runs that used it.
     */
    @PayTransactional(readOnly = true)
    public List<HistoryEntry> history(UUID componentId) {
        load(componentId);
        List<VersionRow> all = store.versions(componentId);
        List<Dated> active = all.stream().filter(v -> v.status() == VersionStatus.ACTIVE).map(VersionRow::dated)
                .toList();
        Map<UUID, VersionStamps> stamps = store.versionStamps(componentId);
        Map<UUID, List<RunUsageView>> usage = usageStore.usages(componentId, null).stream()
                .collect(Collectors.groupingBy(VersionUsage::versionId,
                        Collectors.mapping(u -> usageView(u.usage()), Collectors.toList())));
        return all.stream().map(v -> {
            UUID predecessor = null;
            UUID successor = null;
            UUID endsOnActivation = null;
            EffectivePeriod p = v.spec().period();
            if (v.status() == VersionStatus.ACTIVE) {
                predecessor = active.stream().filter(a -> p.validFrom().equals(a.period().validTo()))
                        .map(Dated::id).findFirst().orElse(null);
                successor = p.validTo() == null ? null : active.stream()
                        .filter(a -> p.validTo().equals(a.period().validFrom())).map(Dated::id).findFirst()
                        .orElse(null);
            } else if (v.status() == VersionStatus.DRAFT) {
                ActivationPlan plan = VersionTimeline.planActivation(v.dated(), active, true);
                endsOnActivation = plan.allowed() && plan.toClose() != null ? plan.toClose().id() : null;
            }
            VersionStamps st = stamps.get(v.id());
            List<RunUsageView> usedBy = usage.getOrDefault(v.id(), List.of());
            return new HistoryEntry(view(v), predecessor, successor, endsOnActivation, st.createdAt(),
                    st.createdBy(), st.updatedAt(), st.updatedBy(), !usedBy.isEmpty(), usedBy);
        }).toList();
    }

    /** The ACTIVE version in force on {@code date} (404 {@code no-version-in-force} when none). */
    @PayTransactional(readOnly = true)
    public VersionView inForce(UUID componentId, LocalDate date) {
        ComponentRow c = load(componentId);
        if (date == null) {
            throw ApiException.unprocessable("date-required", "The date is required");
        }
        List<VersionRow> active = store.activeVersions(componentId);
        Dated hit = VersionTimeline.inForce(active.stream().map(VersionRow::dated).toList(), date)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                        "no-version-in-force", "Pay component " + c.data().code() + " has no ACTIVE version on "
                                + date));
        return active.stream().filter(v -> v.id().equals(hit.id())).findFirst().map(ComponentCatalogueService::view)
                .orElseThrow();
    }

    @PayTransactional
    public VersionView createVersion(UUID componentId, VersionInput in) {
        ComponentRow component = lock(componentId);
        VersionSpec spec = validate(component.data().type(), in);
        requireUnlockedFlags(component, spec);
        return view(loadVersion(componentId, store.insertVersion(componentId, spec)));
    }

    /**
     * "Every change is a new version" (US-PAY-011): creates a DRAFT successor of the ACTIVE version {@code versionId}
     * that starts on {@code validFrom} (strictly inside the version's period) and ends where it ends, with the same
     * content. The DRAFT is then changed ({@link #updateVersion}) and activated with {@code closeOpenEnded}, which ends
     * the predecessor on {@code validFrom}. Refused (409 {@code version-used-by-approved-run}) when a protected run used
     * the predecessor on or after {@code validFrom}.
     */
    @PayTransactional
    public VersionView supersede(UUID componentId, UUID versionId, LocalDate validFrom) {
        ComponentRow component = lock(componentId);
        VersionRow source = loadVersion(componentId, versionId);
        if (source.status() != VersionStatus.ACTIVE) {
            throw ApiException.conflict("version-not-active",
                    "Only an ACTIVE version can be superseded; this one is " + source.status());
        }
        if (validFrom == null) {
            throw ApiException.unprocessable("date-required",
                    "The start date of the new version (validFrom) is required");
        }
        EffectivePeriod p = source.spec().period();
        if (!validFrom.isAfter(p.validFrom()) || !p.contains(validFrom)) {
            throw ApiException.unprocessable("invalid-supersede-date", "The new version starts after " + p.validFrom()
                    + (p.validTo() == null ? "" : " and before " + p.validTo()) + " (inside the superseded version)");
        }
        requireUnchangedForRuns(component, source, p.endingOn(validFrom), "ended on " + validFrom);
        VersionSpec copy = VersionRules.spec(component.data().type(), new EffectivePeriod(validFrom, p.validTo()),
                source.spec().calc(), source.spec().payslip(), source.spec().flags());
        return view(loadVersion(componentId, store.insertVersion(componentId, copy)));
    }

    /** Replaces a DRAFT version. */
    @PayTransactional
    public VersionView updateVersion(UUID componentId, UUID versionId, VersionInput in, int version) {
        ComponentRow component = lock(componentId);
        VersionRow current = loadVersion(componentId, versionId);
        requireDraft(current, "changed");
        requireUnchangedForRuns(component, current, null, "changed");
        VersionSpec spec = validate(component.data().type(), in);
        requireUnlockedFlags(component, spec);
        if (!store.updateDraftVersion(versionId, spec, version)) {
            throw stale("component version");
        }
        return view(loadVersion(componentId, versionId));
    }

    @PayTransactional
    public void deleteVersion(UUID componentId, UUID versionId, int version) {
        ComponentRow component = lock(componentId);
        VersionRow current = loadVersion(componentId, versionId);
        requireDraft(current, "deleted");
        requireUnchangedForRuns(component, current, null, "deleted");
        if (!store.deleteDraftVersion(versionId, version)) {
            throw stale("component version");
        }
    }

    /**
     * DRAFT to ACTIVE. Refused on an INACTIVE component and when another ACTIVE version overlaps; with
     * {@code closeOpenEnded}, an ACTIVE version starting earlier that is open-ended or ends where this one ends is
     * ended on this version's start date, unless a protected run used it on or after that date (409
     * {@code version-used-by-approved-run}).
     */
    @PayTransactional
    public ActivationResult activate(UUID componentId, UUID versionId, int version, boolean closeOpenEnded) {
        ComponentRow component = store.lockComponent(componentId)
                .orElseThrow(() -> ApiException.notFound("Pay component", componentId));
        if (!"ACTIVE".equals(component.status())) {
            throw ApiException.conflict("component-inactive", "Pay component " + component.data().code()
                    + " is INACTIVE; reactivate it before activating a version");
        }
        VersionRow candidate = loadVersion(componentId, versionId);
        requireDraft(candidate, "activated");
        if (candidate.version() != version) {
            throw stale("component version");
        }
        if (candidate.spec().calc().formulaId() != null && !store.formulaUsable(candidate.spec().calc().formulaId())) {
            throw formulaNotFound(candidate.spec().calc().formulaId());
        }
        if (candidate.spec().calc().formulaId() != null) {
            // US-PAY-005 / P9-01: the component's formula must not make the component graph circular
            formulaGraph.requireAcyclic(candidate.spec().period(), new FormulaGraphService.ComponentChange(
                    component.data().code(), candidate.spec().calc().formulaId()));
        }
        List<VersionRow> active = store.activeVersions(componentId);
        ActivationPlan plan = VersionTimeline.planActivation(candidate.dated(),
                active.stream().map(VersionRow::dated).toList(), closeOpenEnded);
        if (!plan.allowed()) {
            throw overlap(component, plan.conflicts());
        }
        VersionView ended = null;
        if (plan.toClose() != null) {
            VersionRow predecessor = loadVersion(componentId, plan.toClose().id());
            LocalDate end = candidate.spec().period().validFrom();
            requireUnchangedForRuns(component, predecessor, predecessor.spec().period().endingOn(end),
                    "ended on " + end);
            store.endVersion(plan.toClose().id(), candidate.spec().period().validFrom());
            ended = view(loadVersion(componentId, plan.toClose().id()));
        }
        if (!store.changeVersionStatus(versionId, VersionStatus.DRAFT, VersionStatus.ACTIVE, version)) {
            throw stale("component version");
        }
        changed(component, "CHANGED", candidate.spec().period().validFrom());
        return new ActivationResult(view(loadVersion(componentId, versionId)), ended);
    }

    /**
     * ACTIVE to RETIRED: the version no longer resolves for any date; a retired version is kept as history. Refused
     * (409 {@code version-used-by-approved-run}) when a protected run used it.
     */
    @PayTransactional
    public VersionView retire(UUID componentId, UUID versionId, int version) {
        ComponentRow component = lock(componentId);
        VersionRow current = loadVersion(componentId, versionId);
        if (current.status() != VersionStatus.ACTIVE) {
            throw ApiException.conflict("version-not-active",
                    "Only an ACTIVE version can be retired; this one is " + current.status());
        }
        requireUnchangedForRuns(component, current, null, "retired");
        if (!store.changeVersionStatus(versionId, VersionStatus.ACTIVE, VersionStatus.RETIRED, version)) {
            throw stale("component version");
        }
        changed(component, "CHANGED", current.spec().period().validFrom());
        return view(loadVersion(componentId, versionId));
    }

    // ============================================================================================ locked system components

    /**
     * Seeds a locked system component and returns it; idempotent.
     * <ul>
     * <li>{@value LockedFlags#ADVANCE_PAY} (decision PAY-P2-27): missing, an engine-owned EARNING with one ACTIVE
     * MANUAL version from {@link #SEED_FROM}, open-ended, with {@link LockedFlags#ADVANCE_PAY_FLAGS} (PIT-exempt, in
     * no basis). A component of that code the tenant created before is taken over (made engine-owned and ACTIVE)
     * when it is an EARNING or ALLOWANCE whose DRAFT / ACTIVE versions already carry the locked flags, and gets the
     * seeded version when it has none.</li>
     * <li>{@value LockedFlags#SI_ARREARS_RECOVERY} (decision PAY-P2C-01): missing, an engine-owned DEDUCTION without a
     * version (the deduction step writes its lines, like the other recoveries). A tenant component of that code is
     * taken over when it is a DEDUCTION whose live versions keep the locked flags (TAXABLE, no SI / trade-union
     * basis).</li>
     * </ul>
     * Otherwise the tenant component is left alone and empty is returned, so the caller does not pay / deduct through
     * a component that would be taxed or insured again (the C&amp;B has to retire the wrong versions first).
     */
    @PayTransactional
    public Optional<UUID> ensureLockedSystemComponent(String code) {
        if (!LockedFlags.locked(code)) {
            throw new IllegalArgumentException(code);
        }
        boolean advance = LockedFlags.ADVANCE_PAY.equals(code);
        ComponentRow c = store.componentByCode(code).orElse(null);
        if (c == null) {
            store.insertSystemComponent(new ComponentData(code,
                    advance ? LockedFlags.ADVANCE_PAY_NAME_VI : LockedFlags.SI_ARREARS_RECOVERY_NAME_VI,
                    advance ? LockedFlags.ADVANCE_PAY_NAME_EN : LockedFlags.SI_ARREARS_RECOVERY_NAME_EN,
                    LockedFlags.type(code), false));
            c = store.componentByCode(code).orElseThrow();
        }
        c = lock(c.id());
        List<VersionRow> live = store.versions(c.id()).stream().filter(v -> v.status() != VersionStatus.RETIRED)
                .toList();
        if (!c.system()) {
            boolean typeOk = advance
                    ? c.data().type() == ComponentType.EARNING || c.data().type() == ComponentType.ALLOWANCE
                    : c.data().type() == ComponentType.DEDUCTION;
            if (!typeOk || live.stream().anyMatch(v -> !LockedFlags.violations(code, v.spec().flags()).isEmpty())) {
                return Optional.empty();
            }
            store.markSystem(c.id());
            c = load(c.id());
        }
        if (advance && live.isEmpty()) {
            VersionSpec spec = VersionRules.spec(c.data().type(), new EffectivePeriod(SEED_FROM, null),
                    VersionRules.calc("MANUAL", null, null, null, null, null),
                    VersionRules.payslip(null, null, true), LockedFlags.ADVANCE_PAY_FLAGS);
            UUID v = store.insertVersion(c.id(), spec);
            if (!store.changeVersionStatus(v, VersionStatus.DRAFT, VersionStatus.ACTIVE, 0)) {
                throw stale("component version");
            }
            changed(c, "CREATED", SEED_FROM);
        }
        return Optional.of(c.id());
    }

    /** Start of a seeded system version: before any payroll the product can run. */
    static final LocalDate SEED_FROM = LocalDate.of(2000, 1, 1);

    /** 422 {@code component-flags-locked} when a version of a locked system component would change those flags. */
    private static void requireUnlockedFlags(ComponentRow c, VersionSpec spec) {
        if (!c.system()) {
            return;
        }
        List<String> wrong = LockedFlags.violations(c.data().code(), spec.flags());
        if (!wrong.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "component-flags-locked", "The PIT / SI flags of"
                    + " the system component " + c.data().code() + " are fixed ("
                    + (LockedFlags.SI_ARREARS_RECOVERY.equals(c.data().code()) ? "not PIT-deductible"
                            : "PIT-exempt") + ", not in the SI or trade-union basis) so the same money is not taxed"
                    + " or insured twice: " + wrong,
                    Map.of("flags", wrong));
        }
    }

    // ============================================================================================ helpers

    /** Validates a version input of a component of {@code type}, flags included (BR-PAY-002). */
    private VersionSpec validate(ComponentType type, VersionInput in) {
        EffectivePeriod period = new EffectivePeriod(in.validFrom(), in.validTo());
        var calc = VersionRules.calc(in.calcMethod(), in.formulaId(), in.defaultAmount(), in.currencyCode(),
                in.roundingMode(), in.roundingUnit());
        if (calc.formulaId() != null && !store.formulaUsable(calc.formulaId())) {
            throw formulaNotFound(calc.formulaId());
        }
        var payslip = VersionRules.payslip(in.payslipGroup(), in.displayOrder(), in.showOnPayslip());
        var flags = flags(in.flags() == null ? FlagsInput.NONE : in.flags());
        return VersionRules.spec(type, period, calc, payslip, flags);
    }

    private static TreatmentFlags flags(FlagsInput f) {
        return TreatmentRules.flags(
                TreatmentRules.pit(f.pitTreatment(), f.pitCapParamKey(), f.pitCapAmount(), f.pitCapPeriod()),
                TreatmentRules.bases(f.siBasis(), f.tuBasis(), f.thirteenthMonthBasis(), f.leavePayBasis(),
                        f.severanceBasis(), f.otRateBasis()),
                TreatmentRules.proration(f.prorated(), f.prorationBasis(), f.nonProratedRule(),
                        f.nonProratedThresholdDays()),
                TreatmentRules.grossNet(f.grossNetScope(), f.netGuaranteed()));
    }

    /** Refuses a type change when a DRAFT or ACTIVE version carries flags a component of {@code type} cannot. */
    private void checkTypeAgainstVersions(ComponentRow c, ComponentType type) {
        List<Map<String, Object>> conflicts = store.versions(c.id()).stream()
                .filter(v -> v.status() != VersionStatus.RETIRED)
                .map(v -> {
                    List<String> wrong = TreatmentRules.notApplicableToType(type, v.spec().flags());
                    if (wrong.isEmpty()) {
                        return null;
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", v.id());
                    m.put("status", v.status().name());
                    m.put("flags", wrong);
                    return m;
                })
                .filter(Objects::nonNull)
                .toList();
        if (!conflicts.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "component-type-conflicts-with-flags", "Pay component "
                    + c.data().code() + " cannot become " + type + ": " + conflicts.size() + " DRAFT / ACTIVE"
                    + " version(s) carry flags a " + type + " component cannot have; change or retire them first",
                    Map.of("conflicts", conflicts));
        }
    }

    /**
     * Refuses a change of version {@code v} to period {@code proposed} ({@code null}: removed or its content changed)
     * that would take away a day a protected payroll run used it on (BR-PAY-004, {@link ApprovedRunGuard}).
     */
    private void requireUnchangedForRuns(ComponentRow c, VersionRow v, EffectivePeriod proposed, String what) {
        List<RunUsage> usages = usageStore.usages(c.id(), v.id()).stream().map(VersionUsage::usage).toList();
        List<RunUsage> broken = ApprovedRunGuard.broken(v.spec().period(), proposed, usages);
        if (broken.isEmpty()) {
            return;
        }
        String runs = broken.stream().map(u -> u.runNo() + " (" + u.status() + ", " + u.period().validFrom() + ".."
                + u.period().validTo().minusDays(1) + ")").collect(Collectors.joining(", "));
        throw new ApiException(HttpStatus.CONFLICT, "version-used-by-approved-run", "Version " + v.id()
                + " of pay component " + c.data().code() + " cannot be " + what + ": submitted or approved payroll"
                + " run(s) used it: " + runs + ". Changes take effect through a new version starting after the"
                + " periods of those runs", Map.of("runs", broken.stream().map(ComponentCatalogueService::usageView)
                        .toList()));
    }

    private static long runCount(List<VersionUsage> used) {
        return used.stream().map(u -> u.usage().runId()).distinct().count();
    }

    static RunUsageView usageView(RunUsage u) {
        return new RunUsageView(u.runId(), u.runNo(), u.status(), u.period().validFrom(), u.period().validTo());
    }

    private ComponentRow load(UUID id) {
        return store.component(id).orElseThrow(() -> ApiException.notFound("Pay component", id));
    }

    /** The component, row-locked until the end of the transaction. */
    private ComponentRow lock(UUID id) {
        return store.lockComponent(id).orElseThrow(() -> ApiException.notFound("Pay component", id));
    }

    private VersionRow loadVersion(UUID componentId, UUID versionId) {
        return store.version(componentId, versionId)
                .orElseThrow(() -> ApiException.notFound("Component version", versionId));
    }

    private static void requireDraft(VersionRow v, String what) {
        if (v.status() != VersionStatus.DRAFT) {
            throw ApiException.conflict("version-not-draft", "Only a DRAFT version can be " + what + "; this one is "
                    + v.status() + ". Create a new version instead");
        }
    }

    private static ApiException formulaNotFound(UUID formulaId) {
        return ApiException.unprocessable("formula-not-found", "Formula " + formulaId
                + " does not exist or is not ACTIVE for this tenant (formulas are defined with the formula engine)");
    }

    private static ApiException overlap(ComponentRow c, List<Dated> conflicts) {
        List<Map<String, Object>> list = conflicts.stream().map(d -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", d.id());
            m.put("validFrom", d.period().validFrom());
            m.put("validTo", d.period().validTo());
            return m;
        }).toList();
        return new ApiException(HttpStatus.CONFLICT, "component-version-overlap",
                "The dates overlap " + conflicts.size() + " ACTIVE version(s) of pay component " + c.data().code()
                        + "; end or retire them first, or activate with closeOpenEnded to end an open-ended one",
                Map.of("conflicts", list));
    }

    private static ApiException systemProtected(ComponentRow c, String what) {
        return ApiException.conflict("system-component-protected",
                "Pay component " + c.data().code() + " is owned by the payroll engine: " + what);
    }

    private static ApiException stale(String what) {
        return ApiException.conflict("stale-version", "The " + what + " was changed by someone else; reload it");
    }

    static ComponentView view(ComponentRow r) {
        return new ComponentView(r.id(), r.data().code(), r.data().nameVi(), r.data().nameEn(), r.data().type().name(),
                r.data().contractAllowance(), r.system(), r.status(), r.version());
    }

    static VersionView view(VersionRow r) {
        var c = r.spec().calc();
        var p = r.spec().payslip();
        return new VersionView(r.id(), r.componentId(), r.spec().period().validFrom(), r.spec().period().validTo(),
                c.method().name(), c.formulaId(), c.defaultAmount(), c.currencyCode(), c.rounding().mode(),
                c.rounding().unit(), p.group(), p.displayOrder(), p.show(), view(r.spec().flags()), r.status().name(),
                r.version());
    }

    static FlagsView view(TreatmentFlags f) {
        var pit = f.pit();
        var b = f.bases();
        var pr = f.proration();
        return new FlagsView(pit.treatment().name(), pit.capParamKey(), pit.capAmount(), name(pit.capPeriod()),
                b.si(), b.tradeUnion(), pr.prorated(), name(pr.basis()), name(pr.nonProratedRule()),
                pr.thresholdDays(), f.grossNet().scope().name(), f.grossNet().netGuaranteed(), b.thirteenthMonth(),
                b.leavePay(), b.severance(), b.otRate());
    }

    private static String name(Enum<?> e) {
        return e == null ? null : e.name();
    }
}
