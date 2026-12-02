package vn.yourhrm.payroll.internal.application.compensation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.payroll.api.CompensationCatalogueChanged;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.BandSpec;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.ScaleSpec;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.ScaleType;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.StepSpec;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.compensation.CompensationStore;
import vn.yourhrm.payroll.internal.infra.compensation.CompensationStore.BandRow;
import vn.yourhrm.payroll.internal.infra.compensation.CompensationStore.ScaleRow;
import vn.yourhrm.payroll.internal.infra.compensation.CompensationStore.StepRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Pay scales (thang bảng lương) and grade bands (US-PAY-015, BR-PAY-007, IF-PAY-P-02). Always on, with or without a
 * payroll subscription (R2-18): People validates salary records and Recruitment offers against them.
 *
 * <ul>
 * <li>A pay scale has a stable code (one namespace with the lookup tables, P6-03, so formulas read it with
 * {@code TABLE}) and a type: AMOUNT steps carry amounts; COEFFICIENT steps carry coefficients of a base, either a
 * Legal Parameter Service key (e.g. the reference level) or a company base amount.</li>
 * <li>Steps (grade × step) are effective-dated; a change is a new step value from a date ({@code closePrevious}
 * ends the value in force). Grades are Core's ({@code JobCatalogue}, checked on the start date).</li>
 * <li>Grade bands are min-mid-max per grade, tenant-wide or per legal entity (the legal entity's own band wins),
 * effective-dated the same way.</li>
 * <li>Every change emits {@code pay.CompensationCatalogueChanged} (codes and dates only).</li>
 * </ul>
 */
@Service
public class CompensationCatalogueService {

    public record ScaleView(UUID id, String code, String name, UUID legalEntityId, String scaleType,
            String baseParamKey, BigDecimal baseAmount, String registeredRef, String status, int version) {
    }

    public record StepView(UUID id, UUID payScaleId, UUID gradeId, String stepCode, int stepNo, BigDecimal amount,
            BigDecimal coefficient, Integer monthsToNextStep, LocalDate validFrom, LocalDate validTo, int version) {
    }

    /** A step resolved on a date: its amount (for COEFFICIENT scales, coefficient × base of that date). */
    public record ResolvedStep(String payScaleCode, String stepCode, UUID gradeId, int stepNo, BigDecimal amount,
            BigDecimal coefficient, BigDecimal base, String baseSource, LocalDate asOf) {
    }

    public record BandView(UUID id, UUID gradeId, UUID legalEntityId, BigDecimal min, BigDecimal mid, BigDecimal max,
            LocalDate validFrom, LocalDate validTo, int version) {
    }

    public record ScaleInput(String code, String name, UUID legalEntityId, String scaleType, String baseParamKey,
            BigDecimal baseAmount, String registeredRef) {
    }

    public record StepInput(UUID gradeId, String stepCode, Integer stepNo, BigDecimal amount, BigDecimal coefficient,
            Integer monthsToNextStep, LocalDate validFrom, LocalDate validTo, Boolean closePrevious) {
    }

    public record BandInput(UUID gradeId, UUID legalEntityId, BigDecimal min, BigDecimal mid, BigDecimal max,
            LocalDate validFrom, LocalDate validTo, Boolean closePrevious) {
    }

    /** Scale of amounts derived from a coefficient (VND, 4 decimals as stored). */
    static final int AMOUNT_SCALE = 4;

    private final CompensationStore store;
    private final PayOutbox outbox;
    private final JobCatalogue jobs;
    private final LegalParameters legal;

    public CompensationCatalogueService(CompensationStore store, PayOutbox outbox, JobCatalogue jobs,
            LegalParameters legal) {
        this.store = store;
        this.outbox = outbox;
        this.jobs = jobs;
        this.legal = legal;
    }

    // ============================================================================================ scales

    @PayTransactional(readOnly = true)
    public List<ScaleView> scales(String status) {
        return store.scales(status == null ? null : status.strip().toUpperCase(Locale.ROOT)).stream()
                .map(CompensationCatalogueService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public ScaleView scale(UUID id) {
        return view(store.scale(id).orElseThrow(() -> ApiException.notFound("pay scale", id)));
    }

    @PayTransactional
    public ScaleView createScale(ScaleInput in) {
        ScaleSpec s = CompensationRules.scale(in.code(), in.name(), in.legalEntityId(), in.scaleType(),
                in.baseParamKey(), in.baseAmount(), in.registeredRef());
        if (store.lookupCodeTaken(s.code())) {
            throw ApiException.conflict("pay-scale-code-taken", "Code " + s.code() + " is already a lookup table"
                    + " (pay scales and lookup tables share one namespace)");
        }
        UUID id = store.insertScale(s);
        emit("PAY_SCALE", "CREATED", id, s.code(), null, null, s.legalEntityId(), null);
        return scale(id);
    }

    /** Name, legal entity, base, registration and status (ACTIVE / INACTIVE); the code and type never change. */
    @PayTransactional
    public ScaleView updateScale(UUID id, ScaleInput in, String status, Integer version) {
        ScaleRow current = store.lockScale(id).orElseThrow(() -> ApiException.notFound("pay scale", id));
        if (version == null || version != current.version()) {
            throw ApiException.conflict("stale-version", "The pay scale was changed by someone else; reload it");
        }
        if (in.code() != null && !in.code().strip().equalsIgnoreCase(current.spec().code())) {
            throw ApiException.unprocessable("pay-scale-code-immutable", "The pay scale code never changes");
        }
        String type = in.scaleType() == null ? current.spec().type().name() : in.scaleType();
        ScaleSpec s = CompensationRules.scale(current.spec().code(), in.name(), in.legalEntityId(), type,
                in.baseParamKey(), in.baseAmount(), in.registeredRef());
        if (s.type() != current.spec().type()) {
            throw ApiException.unprocessable("scale-type-immutable", "The scale type never changes; create a new"
                    + " scale");
        }
        String st = status == null ? current.status() : status.strip().toUpperCase(Locale.ROOT);
        if (!List.of("ACTIVE", "INACTIVE").contains(st)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        store.updateScale(id, s, st, current.version());
        emit("PAY_SCALE", "INACTIVE".equals(st) ? "DEACTIVATED" : "CHANGED", id, s.code(), null, null,
                s.legalEntityId(), null);
        return scale(id);
    }

    @PayTransactional(readOnly = true)
    public List<StepView> steps(UUID scaleId, LocalDate asOf) {
        store.scale(scaleId).orElseThrow(() -> ApiException.notFound("pay scale", scaleId));
        return (asOf == null ? store.steps(scaleId) : store.stepsOn(scaleId, null, asOf)).stream()
                .map(CompensationCatalogueService::view).toList();
    }

    /**
     * A step value from a date. With {@code closePrevious} the value of the same grade and step in force on that date
     * (and open-ended or ending later) is ended the day before; otherwise an overlap is refused (409).
     */
    @PayTransactional
    public StepView addStep(UUID scaleId, StepInput in) {
        ScaleRow scale = store.lockScale(scaleId).orElseThrow(() -> ApiException.notFound("pay scale", scaleId));
        StepSpec s = CompensationRules.step(scale.spec().type(), in.gradeId(), in.stepCode(), in.stepNo(),
                in.amount(), in.coefficient(), in.monthsToNextStep(), in.validFrom(), in.validTo());
        checkGrade(s.gradeId(), s.validFrom());
        if (Boolean.TRUE.equals(in.closePrevious())) {
            store.stepsOn(scaleId, s.stepCode(), s.validFrom()).stream()
                    .filter(r -> java.util.Objects.equals(r.spec().gradeId(), s.gradeId()))
                    .filter(r -> r.spec().validFrom().isBefore(s.validFrom()))
                    .forEach(r -> store.endStep(r.id(), s.validFrom()));
        }
        UUID id = store.insertStep(scaleId, s);
        emit("PAY_SCALE_STEP", "CREATED", id, scale.spec().code(), s.stepCode(), s.gradeId(),
                scale.spec().legalEntityId(), s.validFrom());
        return view(store.step(scaleId, id).orElseThrow());
    }

    /** Is the scale (and step) defined on {@code asOf}? An INACTIVE scale is not. */
    @PayTransactional(readOnly = true)
    public boolean isPayScale(String code, String stepCode, LocalDate asOf) {
        Optional<ScaleRow> scale = store.scaleByCode(upper(code)).filter(s -> "ACTIVE".equals(s.status()));
        if (scale.isEmpty()) {
            return false;
        }
        return stepCode == null || !store.stepsOn(scale.get().id(), upper(stepCode), asOf).isEmpty();
    }

    /** The step of the scale on {@code asOf} (for a grade, when the scale has grades). */
    @PayTransactional(readOnly = true)
    public Optional<ResolvedStep> resolveStep(String code, String stepCode, UUID gradeId, LocalDate asOf) {
        Optional<ScaleRow> scale = store.scaleByCode(upper(code)).filter(s -> "ACTIVE".equals(s.status()));
        if (scale.isEmpty() || stepCode == null) {
            return Optional.empty();
        }
        ScaleRow sc = scale.get();
        List<StepRow> rows = store.stepsOn(sc.id(), upper(stepCode), asOf);
        Optional<StepRow> step = rows.stream().filter(r -> java.util.Objects.equals(r.spec().gradeId(), gradeId))
                .findFirst().or(() -> rows.stream().filter(r -> r.spec().gradeId() == null).findFirst());
        return step.map(r -> resolved(sc, r.spec(), asOf));
    }

    /**
     * Decision P6-03: the amount a formula reads with {@code LOOKUP("<scale>", grade code, step code)} on
     * {@code asOf}: the step of that grade (by Core grade code), else the step without a grade. Empty when the scale,
     * the step or a base is missing (the kernel reports it as a calculation error, never 0).
     */
    @PayTransactional(readOnly = true)
    public Optional<BigDecimal> stepAmountByGradeCode(String scaleCode, String gradeCode, String stepCode,
            LocalDate asOf) {
        Optional<ScaleRow> scale = store.scaleByCode(upper(scaleCode)).filter(s -> "ACTIVE".equals(s.status()));
        if (scale.isEmpty() || stepCode == null) {
            return Optional.empty();
        }
        List<StepRow> rows = store.stepsOn(scale.get().id(), upper(stepCode), asOf);
        java.util.Set<UUID> gradeIds = new java.util.HashSet<>();
        rows.forEach(r -> {
            if (r.spec().gradeId() != null) {
                gradeIds.add(r.spec().gradeId());
            }
        });
        Map<UUID, JobCatalogue.Grade> grades = gradeIds.isEmpty() ? Map.of() : jobs.grades(gradeIds, asOf);
        String g = gradeCode == null ? null : gradeCode.strip();
        Optional<StepRow> step = rows.stream().filter(r -> r.spec().gradeId() != null && g != null
                        && grades.containsKey(r.spec().gradeId())
                        && grades.get(r.spec().gradeId()).code().equalsIgnoreCase(g)).findFirst()
                .or(() -> rows.stream().filter(r -> r.spec().gradeId() == null).findFirst());
        return step.map(r -> resolved(scale.get(), r.spec(), asOf)).map(ResolvedStep::amount);
    }

    private ResolvedStep resolved(ScaleRow sc, StepSpec st, LocalDate asOf) {
        if (sc.spec().type() == ScaleType.AMOUNT) {
            return new ResolvedStep(sc.spec().code(), st.stepCode(), st.gradeId(), st.stepNo(), st.amount(), null,
                    null, null, asOf);
        }
        BigDecimal base;
        String source;
        if (sc.spec().baseParamKey() != null) {
            base = legal.value(sc.spec().baseParamKey(), new LegalParameters.Scope(sc.spec().legalEntityId(), null),
                    asOf).map(LegalParameters.Value::asDecimal).orElse(null);
            source = "PARAM:" + sc.spec().baseParamKey();
        } else {
            base = sc.spec().baseAmount();
            source = "COMPANY_BASE";
        }
        BigDecimal amount = base == null ? null
                : st.coefficient().multiply(base).setScale(AMOUNT_SCALE, RoundingMode.HALF_UP);
        return new ResolvedStep(sc.spec().code(), st.stepCode(), st.gradeId(), st.stepNo(), amount, st.coefficient(),
                base, source, asOf);
    }

    // ============================================================================================ bands

    @PayTransactional(readOnly = true)
    public List<BandView> bands(UUID gradeId) {
        return store.bands(gradeId).stream().map(CompensationCatalogueService::view).toList();
    }

    @PayTransactional
    public BandView addBand(BandInput in) {
        BandSpec b = CompensationRules.band(in.gradeId(), in.legalEntityId(), in.min(), in.mid(), in.max(),
                in.validFrom(), in.validTo());
        checkGrade(b.gradeId(), b.validFrom());
        if (Boolean.TRUE.equals(in.closePrevious())) {
            store.bands(b.gradeId()).stream()
                    .filter(r -> java.util.Objects.equals(r.spec().legalEntityId(), b.legalEntityId()))
                    .filter(r -> r.spec().validFrom().isBefore(b.validFrom())
                            && (r.spec().validTo() == null || r.spec().validTo().isAfter(b.validFrom())))
                    .forEach(r -> store.endBand(r.id(), b.validFrom()));
        }
        UUID id = store.insertBand(b);
        emit("GRADE_BAND", "CREATED", id, null, null, b.gradeId(), b.legalEntityId(), b.validFrom());
        return view(store.band(id).orElseThrow());
    }

    /** The band of the grade on {@code asOf} for the legal entity (its own band, else the tenant-wide one). */
    @PayTransactional(readOnly = true)
    public Optional<BandView> bandOn(UUID gradeId, UUID legalEntityId, LocalDate asOf) {
        return store.bandOn(gradeId, legalEntityId, asOf).map(CompensationCatalogueService::view);
    }

    // ============================================================================================ helpers

    private void checkGrade(UUID gradeId, LocalDate asOf) {
        if (gradeId != null && !jobs.grades(List.of(gradeId), asOf).containsKey(gradeId)) {
            throw ApiException.unprocessable("unknown-grade", "Grade " + gradeId + " is not an active Core grade on "
                    + asOf);
        }
    }

    void emit(String kind, String change, UUID entryId, String code, String stepCode, UUID gradeId,
            UUID legalEntityId, LocalDate effectiveFrom) {
        outbox.publish(new CompensationCatalogueChanged(TenantContext.current().tenantId(), kind, change, entryId,
                code, stepCode, gradeId, legalEntityId, effectiveFrom));
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static ScaleView view(ScaleRow r) {
        ScaleSpec s = r.spec();
        return new ScaleView(r.id(), s.code(), s.name(), s.legalEntityId(), s.type().name(), s.baseParamKey(),
                s.baseAmount(), s.registeredRef(), r.status(), r.version());
    }

    private static StepView view(StepRow r) {
        StepSpec s = r.spec();
        return new StepView(r.id(), r.scaleId(), s.gradeId(), s.stepCode(), s.stepNo(), s.amount(), s.coefficient(),
                s.monthsToNextStep(), s.validFrom(), s.validTo(), r.version());
    }

    private static BandView view(BandRow r) {
        BandSpec b = r.spec();
        return new BandView(r.id(), b.gradeId(), b.legalEntityId(), b.min(), b.mid(), b.max(), b.validFrom(),
                b.validTo(), r.version());
    }
}
