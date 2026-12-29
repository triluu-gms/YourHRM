package vn.yourhrm.payroll.internal.application.siretro;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.application.si.SiLedgerService;
import vn.yourhrm.payroll.internal.domain.siretro.LateInterest;
import vn.yourhrm.payroll.internal.domain.siretro.RetroDeclarationLines;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.payroll.internal.infra.siretro.SiRetroStore;
import vn.yourhrm.payroll.internal.infra.siretro.SiRetroStore.Adjustment;
import vn.yourhrm.payroll.internal.infra.siretro.SiRetroStore.Candidate;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Retroactive SI adjustments with late-payment interest (BR-PAY-048, Payroll phase 2):
 * <ul>
 * <li><b>Detection</b> ({@link #detect}): a past contribution month of the legal entity restated after the month — by
 * the SI history a later paying run posts for the origin month of a retro case (US-PAY-086), or by a manual adjustment
 * of the SI history made after the month — becomes one DETECTED row per employment x month x insurance type, with the
 * old / new SI salary and the contribution deltas.</li>
 * <li><b>Late increase / manual correction</b> ({@link #create}): C&amp;B records a new SI salary for a past month
 * (báo tăng muộn, a declared salary corrected late); confirming it restates the month's SI history (an ADJUSTMENT row,
 * {@link SiLedgerService#restate}).</li>
 * <li><b>Interest</b>: {@link LateInterest} with the legal values {@value #RATE_KEY} (daily rate, a fraction) and
 * {@value #DUE_KEY} (months after the contribution month whose last day is the due date; default 1) of the legal
 * entity as of the day of the estimate, {@code [verify-legal]}. A missing rate leaves the interest empty (note
 * {@code legal-parameter-missing}); it is an estimate: VSS's notice (C12-TS) is authoritative.</li>
 * <li><b>Declaration</b>: CONFIRMED rows are listed on the D02-LT of their declaration month
 * ({@link #declarationLines}, change RETRO / INCREASE for the origin months) and become DECLARED when that file is
 * exported ({@link #declared}).</li>
 * </ul>
 * The feature is off until used: nothing is detected or declared without a call, and a run's results never change.
 * Needs {@code pay.si_retro.manage} on the legal entity.
 */
@Service
public class SiRetroService {

    public static final String RATE_KEY = "SI.LATE_PAYMENT.DAILY_RATE";
    public static final String DUE_KEY = "SI.LATE_PAYMENT.DUE_MONTHS_AFTER";
    static final String PLAN_CODES_KEY = "VSS.D02_LT.PLAN_CODES";
    static final Set<String> TYPES = Set.of("SI", "HI", "UI", "OA_OD");
    static final Set<String> MANUAL_CAUSES = Set.of("LATE_INCREASE", "MANUAL");

    public record AdjustmentView(UUID id, UUID legalEntityId, UUID employmentId, String employeeNo, String fullName,
            LocalDate originMonth, String insuranceType, String cause, BigDecimal oldBasis, BigDecimal newBasis,
            BigDecimal eeDelta, BigDecimal erDelta, LocalDate dueDate, LocalDate interestAsOf, Integer lateDays,
            BigDecimal interestRate, BigDecimal interestAmount, LocalDate declarationMonth,
            UUID declaredDeclarationId, String status, String note, int version) {
    }

    public record DetectRequest(UUID legalEntityId, LocalDate declarationMonth, LocalDate asOf) {
    }

    public record DetectResult(int detected, List<String> notes, List<AdjustmentView> adjustments) {
    }

    /** A late increase or manual correction of a past month: the new SI salary for the given types. */
    public record CreateRequest(UUID employmentId, LocalDate originMonth, List<String> insuranceTypes,
            BigDecimal newBasis, String cause, LocalDate declarationMonth, LocalDate asOf, String note) {
    }

    public record ConfirmRequest(LocalDate declarationMonth, Integer version) {
    }

    public record DismissRequest(String reason, Integer version) {
    }

    /** Totals of the adjustments of a legal entity's declaration month (not DISMISSED). */
    public record Summary(UUID legalEntityId, LocalDate declarationMonth, int adjustments, BigDecimal eeDelta,
            BigDecimal erDelta, BigDecimal interest) {
    }

    private final SiRetroStore store;
    private final SiLedgerStore ledgerStore;
    private final SiLedgerService ledger;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalParameters> legal;
    private final BusinessClock clock;
    private final PayAccess access;

    SiRetroService(SiRetroStore store, SiLedgerStore ledgerStore, SiLedgerService ledger, ProjectionStore projections,
            AuthorizationService authz, ObjectProvider<LegalParameters> legal, BusinessClock clock,
            PayAccess access) {
        this.store = store;
        this.ledgerStore = ledgerStore;
        this.ledger = ledger;
        this.projections = projections;
        this.authz = authz;
        this.legal = legal;
        this.clock = clock;
        this.access = access;
    }

    // ------------------------------------------------------------------------------------------------ API

    @PayTransactional
    public DetectResult detect(DetectRequest r) {
        if (r == null || r.legalEntityId() == null || r.declarationMonth() == null) {
            throw ApiException.unprocessable("si-retro-scope-required",
                    "The legal entity and the declaration month are required");
        }
        scope(r.legalEntityId());
        LocalDate dm = r.declarationMonth().withDayOfMonth(1);
        LocalDate asOf = r.asOf() == null ? clock.today() : r.asOf();
        List<String> notes = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        for (Candidate c : store.candidates(r.legalEntityId(), dm)) {
            LateInterest.Result li = interest(r.legalEntityId(), c.month(), c.eeDelta().add(c.erDelta()), asOf, notes);
            ids.add(store.insert(new Adjustment(null, c.legalEntityId(), c.employmentId(), c.personId(), c.month(),
                    c.insuranceType(), "RETRO_RECALC", c.oldId(), c.newId(), c.oldBasis(), c.newBasis(), c.eeDelta(),
                    c.erDelta(), li.dueDate(), asOf, li.lateDays(), rate(r.legalEntityId(), asOf), li.amount(), dm,
                    null, "DETECTED", null, 0)));
        }
        List<AdjustmentView> views = new ArrayList<>();
        for (UUID id : ids) {
            store.find(id, false).filter(this::visible).map(this::view).ifPresent(views::add);
        }
        return new DetectResult(ids.size(), notes, views);
    }

    /** Records a late increase / manual correction of a past month (DETECTED until confirmed). */
    @PayTransactional
    public List<AdjustmentView> create(CreateRequest r) {
        if (r == null || r.employmentId() == null || r.originMonth() == null || r.newBasis() == null) {
            throw ApiException.unprocessable("si-retro-input-required",
                    "The employment, the origin month and the new SI salary are required");
        }
        if (r.newBasis().signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more");
        }
        String cause = r.cause() == null ? "MANUAL" : r.cause().strip().toUpperCase(Locale.ROOT);
        if (!MANUAL_CAUSES.contains(cause)) {
            throw ApiException.unprocessable("invalid-cause", "The cause is LATE_INCREASE or MANUAL");
        }
        var profile = projections.profile(r.employmentId())
                .orElseThrow(() -> ApiException.notFound("employment", r.employmentId()));
        scope(profile.legalEntityId());
        LocalDate origin = r.originMonth().withDayOfMonth(1);
        if (!access.employmentVisible(r.employmentId(), PayAccess.Window.month(origin))) {
            throw ApiException.notFound("employment", r.employmentId());
        }
        LocalDate dm = (r.declarationMonth() == null ? clock.today() : r.declarationMonth()).withDayOfMonth(1);
        if (!dm.isAfter(origin)) {
            throw ApiException.unprocessable("si-retro-month-invalid",
                    "The declaration month must be after the origin month");
        }
        List<String> types = r.insuranceTypes() == null || r.insuranceTypes().isEmpty()
                ? List.of("SI", "HI", "UI")
                : r.insuranceTypes().stream().map(t -> t.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        if (!TYPES.containsAll(types)) {
            throw ApiException.unprocessable("invalid-insurance-type", "The types are among " + TYPES);
        }
        LocalDate asOf = r.asOf() == null ? clock.today() : r.asOf();
        String note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        List<String> notes = new ArrayList<>();
        List<AdjustmentView> out = new ArrayList<>();
        for (String type : types) {
            SiLedgerStore.Row cur = ledgerStore.current(r.employmentId(), origin, type)
                    .orElseThrow(() -> ApiException.unprocessable("si-row-missing", "The SI history has no " + type
                            + " row for " + origin.toString().substring(0, 7) + "; post or load the month first"));
            if (cur.eeRate() == null || cur.erRate() == null) {
                throw ApiException.unprocessable("si-rates-unknown", "The " + type + " row of "
                        + origin.toString().substring(0, 7) + " has no rates; adjust it in the SI history");
            }
            BigDecimal ee = amount(r.newBasis(), cur.eeRate()).subtract(nz(cur.eeAmount()));
            BigDecimal er = amount(r.newBasis(), cur.erRate()).subtract(nz(cur.erAmount()));
            LateInterest.Result li = interest(profile.legalEntityId(), origin, ee.add(er), asOf, notes);
            UUID id = store.insert(new Adjustment(null, profile.legalEntityId(), r.employmentId(), profile.personId(),
                    origin, type, cause, cur.id(), null, cur.basisAmount(), r.newBasis(), ee, er, li.dueDate(), asOf,
                    li.lateDays(), rate(profile.legalEntityId(), asOf), li.amount(), dm, null, "DETECTED", note, 0));
            out.add(view(store.find(id, false).orElseThrow()));
        }
        return out;
    }

    @PayTransactional(readOnly = true)
    public List<AdjustmentView> list(UUID legalEntityId, LocalDate declarationMonth, String status,
            UUID employmentId) {
        scope(legalEntityId);
        return store.list(legalEntityId, declarationMonth, status == null ? null : status.toUpperCase(Locale.ROOT),
                employmentId).stream().filter(this::visible).map(this::view).toList();
    }

    @PayTransactional(readOnly = true)
    public Summary summary(UUID legalEntityId, LocalDate declarationMonth) {
        scope(legalEntityId);
        BigDecimal ee = BigDecimal.ZERO;
        BigDecimal er = BigDecimal.ZERO;
        BigDecimal interest = BigDecimal.ZERO;
        int n = 0;
        for (Adjustment a : store.list(legalEntityId, declarationMonth, null, null)) {
            if ("DISMISSED".equals(a.status())) {
                continue;
            }
            n++;
            ee = ee.add(a.eeDelta());
            er = er.add(a.erDelta());
            interest = interest.add(nz(a.interestAmount()));
        }
        return new Summary(legalEntityId, declarationMonth == null ? null : declarationMonth.withDayOfMonth(1), n, ee,
                er, interest);
    }

    /**
     * DETECTED → CONFIRMED (listed on the D02-LT of the declaration month). A late increase / manual correction
     * restates the origin month's SI history now.
     */
    @PayTransactional
    public AdjustmentView confirm(UUID id, ConfirmRequest r) {
        Adjustment a = editable(id, r == null ? null : r.version());
        if (!"DETECTED".equals(a.status())) {
            throw ApiException.conflict("si-retro-not-detected", "Only a DETECTED adjustment can be confirmed");
        }
        LocalDate dm = r.declarationMonth() == null ? a.declarationMonth() : r.declarationMonth().withDayOfMonth(1);
        if (!dm.isAfter(a.originMonth())) {
            throw ApiException.unprocessable("si-retro-month-invalid",
                    "The declaration month must be after the origin month");
        }
        UUID newRow = null;
        if (MANUAL_CAUSES.contains(a.cause())) {
            SiLedgerStore.Row cur = ledgerStore.current(a.employmentId(), a.originMonth(), a.insuranceType())
                    .orElseThrow(() -> ApiException.conflict("si-row-missing", "The SI row of the month is gone"));
            if (!cur.id().equals(a.oldContributionId())) {
                throw ApiException.conflict("si-row-changed",
                        "The SI history of the month changed since the adjustment was recorded; record it again");
            }
            newRow = ledger.restate(cur, new SiLedgerService.Adjustment("CONTRIBUTE", null, a.newBasis(),
                    nz(cur.eeAmount()).add(a.eeDelta()), nz(cur.erAmount()).add(a.erDelta())));
        }
        store.confirm(id, dm, newRow);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional
    public AdjustmentView dismiss(UUID id, DismissRequest r) {
        Adjustment a = editable(id, r == null ? null : r.version());
        String reason = r.reason() == null || r.reason().isBlank() ? null : r.reason().strip();
        if (reason == null) {
            throw ApiException.unprocessable("si-retro-reason-required", "Give the reason of the dismissal");
        }
        if ("CONFIRMED".equals(a.status()) && MANUAL_CAUSES.contains(a.cause())) {
            throw ApiException.conflict("si-retro-restated",
                    "The SI history was already restated; correct it in the SI history instead");
        }
        if (!Set.of("DETECTED", "CONFIRMED").contains(a.status())) {
            throw ApiException.conflict("si-retro-closed", "The adjustment is already " + a.status());
        }
        store.dismiss(id, reason);
        return view(store.find(id, false).orElseThrow());
    }

    // ------------------------------------------------------------------------------- D02-LT (SiDeclarationService)

    /** The D02-LT lines of the confirmed adjustments of the legal entity's month (no permission check: the caller's). */
    public List<RetroDeclarationLines.Line> declarationLines(UUID legalEntityId, LocalDate month) {
        List<RetroDeclarationLines.Item> items = store.declarable(legalEntityId, month).stream()
                .map(a -> new RetroDeclarationLines.Item(a.employmentId(), a.personId(), a.cause(), a.originMonth(),
                        a.insuranceType(), a.oldBasis(), a.newBasis())).toList();
        if (items.isEmpty()) {
            return List.of();
        }
        Map<String, String> plans = new HashMap<>();
        if (value(legalEntityId, PLAN_CODES_KEY, month).orElse(null) instanceof Map<?, ?> m) {
            m.forEach((k, v) -> plans.put(String.valueOf(k), String.valueOf(v)));
        }
        return RetroDeclarationLines.lines(items, plans);
    }

    /** The D02-LT of the month was exported: its confirmed adjustments are DECLARED. */
    public void declared(UUID legalEntityId, LocalDate month, UUID declarationId) {
        store.markDeclared(legalEntityId, month, declarationId);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private Adjustment editable(UUID id, Integer version) {
        Adjustment a = store.find(id, true).orElseThrow(() -> ApiException.notFound("SI retro adjustment", id));
        scope(a.legalEntityId());
        if (!visible(a)) {
            throw ApiException.notFound("SI retro adjustment", id);
        }
        if (version == null || version != a.version()) {
            throw ApiException.conflict("stale-version", "The adjustment was changed; reload it");
        }
        return a;
    }

    private LateInterest.Result interest(UUID le, LocalDate origin, BigDecimal delta, LocalDate asOf,
            List<String> notes) {
        BigDecimal rate = rate(le, asOf);
        if (rate == null && !notes.contains("legal-parameter-missing: " + RATE_KEY)) {
            notes.add("legal-parameter-missing: " + RATE_KEY);
        }
        int due = value(le, DUE_KEY, asOf).map(v -> new BigDecimal(v.toString()).intValue()).orElse(1);
        return LateInterest.compute(origin, delta, rate, due, asOf);
    }

    private BigDecimal rate(UUID le, LocalDate asOf) {
        return value(le, RATE_KEY, asOf).map(v -> new BigDecimal(v.toString())).orElse(null);
    }

    private Optional<Object> value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        return lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
    }

    private void scope(UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.SI_RETRO,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private boolean visible(Adjustment a) {
        return access.employmentVisible(a.employmentId(), PayAccess.Window.month(a.originMonth()));
    }

    private AdjustmentView view(Adjustment a) {
        var p = projections.profile(a.employmentId()).orElse(null);
        return new AdjustmentView(a.id(), a.legalEntityId(), a.employmentId(), p == null ? null : p.employeeNo(),
                p == null ? null : p.fullName(), a.originMonth(), a.insuranceType(), a.cause(), a.oldBasis(),
                a.newBasis(), a.eeDelta(), a.erDelta(), a.dueDate(), a.interestAsOf(), a.lateDays(), a.interestRate(),
                a.interestAmount(), a.declarationMonth(), a.declaredDeclarationId(), a.status(), a.note(), a.version());
    }

    private static BigDecimal amount(BigDecimal basis, BigDecimal rate) {
        return basis.multiply(rate).setScale(0, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
