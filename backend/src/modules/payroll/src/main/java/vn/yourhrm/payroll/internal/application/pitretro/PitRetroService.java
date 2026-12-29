package vn.yourhrm.payroll.internal.application.pitretro;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.pit.PitDeclarationService;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.pitretro.PitRetro;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.pitretro.PitRetroStore;
import vn.yourhrm.payroll.internal.infra.pitretro.PitRetroStore.Recalc;
import vn.yourhrm.payroll.internal.infra.pitretro.PitRetroStore.Setting;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * How retro pay is taxed (BR-PAY-064, Payroll phase 2; {@code [verify-legal]}): per legal entity from a payment month
 * on, PAYMENT_MONTH (default, Phase 1: retro pay is taxed with the month it is paid in) or ORIGIN_MONTH (recalculated
 * in its origin month, {@link PitRetro}). The paying run calls {@link #apply} for each retro case it pays (hook in
 * {@code RetroPay}); under PAYMENT_MONTH the adjustments come back unchanged, so nothing changes until a legal entity
 * opts in. The origin-month recalculations of frozen runs feed the supplementary 05/KK report ({@link #report}) and
 * the year-end finalisation ({@link #forFinalisationOfPerson}).
 *
 * <p>Settings need {@code pay.pit_retro.configure}; the report {@code pay.pit.view}; on the legal entity.
 */
@Service
public class PitRetroService {

    public static final String PAYMENT_MONTH = "PAYMENT_MONTH";
    public static final String ORIGIN_MONTH = "ORIGIN_MONTH";
    static final Set<String> MODES = Set.of(PAYMENT_MONTH, ORIGIN_MONTH);

    public record SettingRequest(UUID legalEntityId, String mode, LocalDate effectiveFrom, String note) {
    }

    /** The mode in force for a payment month and the history of settings. */
    public record SettingsView(UUID legalEntityId, String currentMode, LocalDate asOfMonth, List<Setting> history) {
    }

    public record RecalcView(UUID id, UUID runId, String runStatus, UUID employmentId, String employeeNo,
            String fullName, LocalDate originMonth, LocalDate paymentMonth, String residency, BigDecimal baseTaxable,
            BigDecimal taxableDelta, BigDecimal originalTax, BigDecimal recalculatedTax, BigDecimal taxDelta) {
    }

    /**
     * What {@link #apply} did with one retro case: the adjustments the paying run carries, whether the origin month
     * was recalculated (ORIGIN_MONTH) and, when ORIGIN_MONTH was configured but the origin month's legal values are
     * missing, that month (PAY-P2-19: the case is taxed in the payment month and the run gets a WARN exception).
     */
    public record Applied(List<Adjustment> adjustments, boolean recalculated, LocalDate originParamsMissing) {
    }

    /** Supplementary-return listing of a legal entity's origin months (frozen runs only). */
    public record Report(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth, List<RecalcView> rows,
            BigDecimal taxableDelta, BigDecimal taxDelta) {
    }

    private final PitRetroStore store;
    private final PitStore pit;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final PayAccess access;
    private final PitDeclarationService declarations;

    PitRetroService(PitRetroStore store, PitStore pit, ProjectionStore projections, AuthorizationService authz,
            ObjectProvider<LegalParameters> legal, PayAccess access, PitDeclarationService declarations) {
        this.declarations = declarations;
        this.store = store;
        this.pit = pit;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.access = access;
    }

    // ------------------------------------------------------------------------------------------------ settings

    @PayTransactional(readOnly = true)
    public SettingsView settings(UUID legalEntityId, LocalDate asOfMonth) {
        scope(legalEntityId, PayrollPermissions.PIT_RETRO);
        LocalDate m = asOfMonth == null ? null : asOfMonth.withDayOfMonth(1);
        String mode = m == null ? null : mode(legalEntityId, m);
        return new SettingsView(legalEntityId, mode, m, store.settings(legalEntityId));
    }

    /** Adds a setting from a payment month on (append-only; one per legal entity and month). */
    @PayTransactional
    public SettingsView set(SettingRequest r) {
        if (r == null || r.legalEntityId() == null || r.mode() == null || r.effectiveFrom() == null) {
            throw ApiException.unprocessable("pit-retro-input-required",
                    "The legal entity, the mode and the first payment month are required");
        }
        scope(r.legalEntityId(), PayrollPermissions.PIT_RETRO);
        String mode = r.mode().strip().toUpperCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw ApiException.unprocessable("invalid-mode", "The mode is PAYMENT_MONTH or ORIGIN_MONTH");
        }
        if (store.settingExists(r.legalEntityId(), r.effectiveFrom())) {
            throw ApiException.conflict("pit-retro-setting-exists",
                    "A setting from that month exists; choose the next month");
        }
        store.insertSetting(r.legalEntityId(), mode, r.effectiveFrom(),
                r.note() == null || r.note().isBlank() ? null : r.note().strip());
        LocalDate m = r.effectiveFrom().withDayOfMonth(1);
        return new SettingsView(r.legalEntityId(), mode(r.legalEntityId(), m), m, store.settings(r.legalEntityId()));
    }

    /** The mode in force for a payment month (PAYMENT_MONTH when nothing is configured). */
    public String mode(UUID legalEntityId, LocalDate paymentMonth) {
        return store.inForce(legalEntityId, paymentMonth).map(Setting::mode).orElse(PAYMENT_MONTH);
    }

    // ------------------------------------------------------------------------------------------------ run hook

    /**
     * The adjustments of one retro case as the paying run should carry them: unchanged under PAYMENT_MONTH; under
     * ORIGIN_MONTH with the base offset and the origin-month PIT difference ({@link PitRetro}), recorded in
     * {@code pay.pit_retro_recalc}. Runs inside the snapshot transaction; never checks permissions (the run did).
     *
     * @param paymentMonth the paying run's PIT month
     * @param originMonth  the origin run's PIT month (taxed there; nothing changes when it is not before the payment
     *                     month)
     * @param from first day of the origin period
     * @param to   last day of the origin period
     * @return the adjustments to carry; {@link Applied#originParamsMissing()} set when ORIGIN_MONTH could not be
     *         applied for lack of the origin month's legal values (the case falls back to the payment month)
     */
    public Applied apply(UUID runId, LocalDate paymentMonth, UUID retroCaseId, UUID employmentId,
            UUID personId, UUID legalEntityId, LocalDate originMonth, LocalDate from, LocalDate to,
            List<Adjustment> adjustments) {
        if (!ORIGIN_MONTH.equals(mode(legalEntityId, paymentMonth)) || adjustments.isEmpty()
                || !originMonth.withDayOfMonth(1).isBefore(paymentMonth.withDayOfMonth(1))) {
            store.deleteOfRun(runId, retroCaseId);
            return new Applied(adjustments, false, null);
        }
        LocalDate om = originMonth.withDayOfMonth(1);
        PitRetro.Base base = base(employmentId, personId, legalEntityId, om, runId);
        PitRetro.Result r;
        try {
            r = PitRetro.recalculate(adjustments, base, legalSource(legalEntityId), om, from, to);
        } catch (CalcError e) {
            // PAY-P2-19: the origin month's legal values are missing: taxed in the payment month, never silently
            // (the caller raises RunChecks.PIT_RETRO_ORIGIN_PARAMS_MISSING, WARN by default)
            store.deleteOfRun(runId, retroCaseId);
            return new Applied(adjustments, false, om);
        }
        store.replace(new Recalc(null, runId, null, retroCaseId, employmentId, personId, legalEntityId, om,
                paymentMonth, base.resident() ? "RESIDENT" : "NON_RESIDENT", base.taxable(), r.taxableDelta(),
                r.originalTax(), r.recalculatedTax(), r.taxDelta()));
        return new Applied(r.adjustments(), true, null);
    }

    /**
     * PAY-P2-18: the approval of a paying run brings the 05/KK of each origin period it recalculated up to date (a
     * supplementary DRAFT when the period's return was already filed, {@link PitDeclarationService#retroSupplement}).
     * Called inside the approval transaction; returns the returns touched.
     */
    public List<UUID> supplements(UUID runId) {
        java.util.Set<java.util.Map.Entry<UUID, LocalDate>> periods = new java.util.LinkedHashSet<>();
        for (Recalc x : store.ofRun(runId)) {
            periods.add(java.util.Map.entry(x.legalEntityId(), x.originMonth()));
        }
        List<UUID> out = new java.util.ArrayList<>();
        for (var p : periods) {
            declarations.retroSupplement(p.getKey(), p.getValue(), runId).filter(id -> !out.contains(id))
                    .ifPresent(out::add);
        }
        return out;
    }

    /** Drops the recalculations of a run being prepared again (the snapshot writes them anew). */
    public void reset(UUID runId) {
        store.deleteRun(runId);
    }

    private PitRetro.Base base(UUID employmentId, UUID personId, UUID legalEntityId, LocalDate originMonth,
            UUID runId) {
        CalcInput.Prior prior = pit.prior(employmentId, legalEntityId, originMonth, runId);
        BigDecimal taxable = prior.taxable();
        for (Recalc earlier : store.frozenOf(employmentId, originMonth, runId)) {
            taxable = taxable.add(earlier.taxableDelta());
        }
        Optional<PitStore.Withholding> last = pit.ofPersonYear(personId, originMonth.getYear()).stream()
                .filter(w -> w.employmentId().equals(employmentId) && w.legalEntityId().equals(legalEntityId)
                        && w.taxMonth().withDayOfMonth(1).equals(originMonth))
                .reduce((a, b) -> b);
        boolean resident;
        boolean family;
        int dependants;
        if (last.isPresent()) {
            resident = "RESIDENT".equals(last.get().residency());
            family = last.get().familyApplied();
            dependants = last.get().dependants();
        } else {
            LocalDate end = originMonth.plusMonths(1).minusDays(1);
            var p = projections.profile(employmentId).orElse(null);
            resident = p == null || !"NON_RESIDENT".equals(p.taxResidency());
            family = resident && pit.claimsFamily(employmentId, end);
            dependants = family ? projections.dependantCount(employmentId, originMonth) : 0;
        }
        return new PitRetro.Base(resident, family, dependants, taxable, prior.insurance(), prior.otherDeductions());
    }

    // ------------------------------------------------------------------------------------------------ reads

    @PayTransactional(readOnly = true)
    public Report report(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonth) {
        scope(legalEntityId, PayrollPermissions.PIT_VIEW);
        if (fromMonth == null || toMonth == null || toMonth.isBefore(fromMonth)) {
            throw ApiException.unprocessable("pit-retro-months-invalid", "The months are required, from before to");
        }
        List<RecalcView> rows = store.ofLegalEntity(legalEntityId, fromMonth, toMonth).stream()
                .filter(x -> PitStore.FROZEN.contains(x.runStatus()))
                .filter(x -> access.employmentVisible(x.employmentId(), PayAccess.Window.month(x.originMonth())))
                .map(this::view).toList();
        BigDecimal td = rows.stream().map(RecalcView::taxableDelta).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal tx = rows.stream().map(RecalcView::taxDelta).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Report(legalEntityId, fromMonth.withDayOfMonth(1), toMonth.withDayOfMonth(1), rows, td, tx);
    }

    /**
     * Frozen origin-month recalculations of a person's tax year over all the person's employments in the tenant
     * (PAY-P2-20, BR-PAY-063): the finalisation of the authorised employment counts the retro taxed in an earlier
     * employment of a group transfer too. The caller filters by legal entity and checked its permission.
     */
    public List<Recalc> forFinalisationOfPerson(UUID personId, int taxYear) {
        return store.frozenOfPersonYear(personId, taxYear);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private RecalcView view(Recalc x) {
        var p = projections.profile(x.employmentId()).orElse(null);
        return new RecalcView(x.id(), x.runId(), x.runStatus(), x.employmentId(), p == null ? null : p.employeeNo(),
                p == null ? null : p.fullName(), x.originMonth(), x.paymentMonth(), x.residency(), x.baseTaxable(),
                x.taxableDelta(), x.originalTax(), x.recalculatedTax(), x.taxDelta());
    }

    private LegalSource legalSource(UUID legalEntityId) {
        LegalParameters lp = legal.getIfAvailable();
        return (key, asOf) -> lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(legalEntityId, null), asOf).map(LegalParameters.Value::value);
    }

    private void scope(UUID legalEntityId, String permission) {
        if (legalEntityId == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }
}
