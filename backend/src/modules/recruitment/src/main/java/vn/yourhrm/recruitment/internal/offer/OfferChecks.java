package vn.yourhrm.recruitment.internal.offer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.MinWageRegions;
import vn.yourhrm.people.api.CompensationCatalogue;
import vn.yourhrm.recruitment.internal.interview.SelectionCatalogues;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * The checks of an offer (BR-REC-041, 043, 047; C-04..C-07). Every legal limit is read from the Legal Parameter
 * Service for the work location on the start date, under the keys People uses for contracts and salary records, so an
 * offer and the contract that follows it are judged by the same values. Nothing here is hard-coded law.
 *
 * <ul>
 *   <li>Band (C16, Payroll's grade band through People's {@link CompensationCatalogue}): compa-ratio = base salary /
 *       band midpoint ((min + max) / 2); outside the band needs a justification (it then routes to the extra
 *       approval step via the {@code outOfBand} condition).</li>
 *   <li>Regional minimum wage (C-06) for the region of the work location; probation pay too.</li>
 *   <li>Probation (C-04/C-05): days within the limit of the job level, pay at least the minimum %, none when the
 *       contract is shorter than the threshold.</li>
 *   <li>Age (C-07): under the minimum working age blocks unless the tenant allows it (then a warning); under the
 *       adult age is a warning and is recorded on the offer.</li>
 *   <li>Vacancy (BR-REC-047): the requisition must still have a free vacancy.</li>
 * </ul>
 */
@Component
class OfferChecks {

    static final String MIN_WAGE_MONTHLY = "salary.min_wage.monthly_by_region";
    static final String PROBATION_MAX_DAYS = "contract.probation.max_days";
    static final String PROBATION_MIN_PAY_PCT = "contract.probation.min_pay_pct";
    static final String SHORT_TERM_THRESHOLD_MONTHS = "contract.short_term.threshold_months";
    static final String ADULT_AGE_YEARS = "person.minor.age_years";
    /** Proposed new key (D-rec-dev3-10): the minimum working age (C-07, Labour Code Art. 143). */
    static final String MIN_WORKING_AGE_YEARS = "labour.min_working_age_years";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** BLOCK stops submit and send; WARN is shown and kept. */
    record Finding(String code, String severity, String message, Map<String, Object> details) {
        static Finding block(String code, String message, Map<String, Object> details) {
            return new Finding(code, "BLOCK", message, details);
        }

        static Finding warn(String code, String message, Map<String, Object> details) {
            return new Finding(code, "WARN", message, details);
        }
    }

    record Terms(LocalDate startDate, String employmentType, Integer contractTermMonths, Integer probationDays,
            BigDecimal probationPct, String salaryBasis, BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount,
            String outOfBandJustification, String jobLevelCode, UUID gradeId, UUID workLocationId) {
    }

    /** The findings plus the derived band facts the offer stores. */
    record Outcome(List<Finding> findings, BigDecimal compaRatio, boolean outOfBand, boolean minorAtStart) {
        boolean blocked() {
            return findings.stream().anyMatch(f -> "BLOCK".equals(f.severity()));
        }
    }

    private final LegalParameters legal;
    private final MinWageRegions regions;
    private final ObjectProvider<CompensationCatalogue> bands;
    private final SelectionCatalogues settings;

    OfferChecks(LegalParameters legal, MinWageRegions regions, ObjectProvider<CompensationCatalogue> bands,
            SelectionCatalogues settings) {
        this.legal = legal;
        this.regions = regions;
        this.bands = bands;
        this.settings = settings;
    }

    Outcome check(SelectionContext ctx, Terms t, boolean vacancyAlreadyReserved) {
        List<Finding> out = new ArrayList<>();
        Scope scope = new Scope(ctx.legalEntityId(), t.workLocationId());
        LocalDate on = t.startDate();

        // band and compa-ratio
        BigDecimal compa = null;
        boolean outOfBand = false;
        Optional<CompensationCatalogue.Band> band = t.gradeId() == null ? Optional.empty()
                : bands.getIfAvailable(() -> CompensationCatalogue.NONE).band(null, null, t.gradeId(), on);
        if (band.isEmpty() || band.get().min() == null || band.get().max() == null) {
            out.add(Finding.warn("band-unavailable", "No salary band for the grade on " + on
                    + "; the compa-ratio is not computed", Map.of()));
        } else {
            BigDecimal min = band.get().min();
            BigDecimal max = band.get().max();
            BigDecimal mid = min.add(max).divide(BigDecimal.TWO, 4, RoundingMode.HALF_UP);
            if (mid.signum() > 0) {
                compa = t.baseSalaryAmount().divide(mid, 4, RoundingMode.HALF_UP);
            }
            outOfBand = t.baseSalaryAmount().compareTo(min) < 0 || t.baseSalaryAmount().compareTo(max) > 0;
            if (outOfBand && (t.outOfBandJustification() == null || t.outOfBandJustification().isBlank())) {
                out.add(Finding.block("out-of-band-justification-required", "The salary is outside the band of the "
                        + "grade; give a justification (it adds the out-of-band approval)", Map.of()));
            } else if (outOfBand) {
                out.add(Finding.warn("out-of-band", "The salary is outside the band of the grade", Map.of()));
            }
        }

        // regional minimum wage (C-06)
        BigDecimal minimum = null;
        var region = (t.workLocationId() != null ? regions.forLocation(t.workLocationId(), on)
                : regions.forLegalEntity(ctx.legalEntityId(), on)).map(MinWageRegions.Resolution::region);
        if (region.isEmpty()) {
            out.add(Finding.block("min-wage-region-unknown", "The minimum-wage region of the work location on " + on
                    + " cannot be determined", Map.of()));
        } else {
            Object v = legal.value(MIN_WAGE_MONTHLY, scope, on).map(LegalParameters.Value::asMap)
                    .map(m -> m.get(region.get().name())).orElse(null);
            if (v == null) {
                out.add(missing(MIN_WAGE_MONTHLY, on));
            } else {
                minimum = new BigDecimal(v.toString());
                if (!"FULL_TIME".equals(t.employmentType())) {
                    out.add(Finding.warn("minimum-wage-not-checked", "The monthly minimum wage is checked for "
                            + "full-time offers only", Map.of()));
                } else if (t.baseSalaryAmount().compareTo(minimum) < 0) {
                    out.add(Finding.block("below-minimum-wage", "The salary is below the regional minimum wage of "
                            + "region " + region.get() + " on " + on, Map.of("region", region.get().name())));
                }
            }
        }

        // probation (C-04, C-05)
        int days = t.probationDays() == null ? 0 : t.probationDays();
        if (days > 0) {
            legal.value(SHORT_TERM_THRESHOLD_MONTHS, scope, on).ifPresentOrElse(th -> {
                if (t.contractTermMonths() != null && t.contractTermMonths() < th.asInt()) {
                    out.add(Finding.block("probation-not-allowed", "No probation in a contract shorter than "
                            + th.asInt() + " month(s)", Map.of("thresholdMonths", th.asInt())));
                }
            }, () -> out.add(missing(SHORT_TERM_THRESHOLD_MONTHS, on)));
            if (t.jobLevelCode() == null) {
                out.add(Finding.block("job-level-required", "The opening has no job level; the probation limit "
                        + "cannot be checked", Map.of()));
            } else {
                Object max = legal.value(PROBATION_MAX_DAYS, scope, on).map(LegalParameters.Value::asMap)
                        .map(m -> m.get(t.jobLevelCode())).orElse(null);
                if (max == null) {
                    out.add(missing(PROBATION_MAX_DAYS, on));
                } else if (days > ((Number) max).intValue()) {
                    out.add(Finding.block("probation-too-long", "Probation of " + days + " days exceeds the legal "
                            + "maximum of " + max + " days for level " + t.jobLevelCode(),
                            Map.of("maxDays", max, "level", t.jobLevelCode())));
                }
            }
            if (t.probationPct() == null) {
                out.add(Finding.block("probation-pct-required", "Give the probation pay (% of the salary)", Map.of()));
            } else {
                var floor = legal.value(PROBATION_MIN_PAY_PCT, scope, on).map(LegalParameters.Value::asDecimal);
                if (floor.isEmpty()) {
                    out.add(missing(PROBATION_MIN_PAY_PCT, on));
                } else if (t.probationPct().compareTo(floor.get()) < 0) {
                    out.add(Finding.block("probation-pct-below-floor", "Probation pay must be at least "
                            + floor.get().stripTrailingZeros().toPlainString() + " % of the salary",
                            Map.of("minPct", floor.get())));
                }
                if (minimum != null && "FULL_TIME".equals(t.employmentType())) {
                    BigDecimal pay = t.baseSalaryAmount().multiply(t.probationPct())
                            .divide(HUNDRED, 4, RoundingMode.HALF_UP);
                    if (pay.compareTo(minimum) < 0) {
                        out.add(Finding.block("probation-below-minimum-wage", "Probation pay is below the regional "
                                + "minimum wage", Map.of()));
                    }
                }
            }
        }

        // age at start (C-07)
        boolean minor = false;
        if (ctx.candidateBirthDate() == null) {
            out.add(Finding.warn("birth-date-unknown", "The candidate's birth date is unknown; the minimum working "
                    + "age is not checked", Map.of()));
        } else {
            int age = Period.between(ctx.candidateBirthDate(), on).getYears();
            var minAge = legal.value(MIN_WORKING_AGE_YEARS, scope, on).map(LegalParameters.Value::asInt);
            if (minAge.isEmpty()) {
                out.add(Finding.warn("legal-parameter-missing", "Legal parameter " + MIN_WORKING_AGE_YEARS
                        + " is not defined on " + on + "; the minimum working age is not checked",
                        Map.of("key", MIN_WORKING_AGE_YEARS)));
            } else if (age < minAge.get()) {
                String msg = "The candidate is " + age + " at the start date, under the minimum working age of "
                        + minAge.get();
                out.add(settings.allowUnderMinimumAge(ctx.legalEntityId())
                        ? Finding.warn("under-minimum-age", msg + " (allowed by tenant policy: record the legal "
                                + "conditions)", Map.of("age", age))
                        : Finding.block("under-minimum-age", msg, Map.of("age", age)));
            }
            var adult = legal.value(ADULT_AGE_YEARS, scope, on).map(LegalParameters.Value::asInt);
            if (adult.isPresent() && age < adult.get()) {
                minor = true;
                out.add(Finding.warn("minor-at-start", "The candidate is under " + adult.get() + " at the start "
                        + "date: the rules for minor workers apply", Map.of("age", age)));
            }
        }

        // vacancy (BR-REC-047)
        if (!vacancyAlreadyReserved && ctx.filledCount() + ctx.reservedCount() >= ctx.vacancies()) {
            out.add(Finding.block("no-free-vacancy", "The requisition has no free vacancy (" + ctx.filledCount()
                    + " filled, " + ctx.reservedCount() + " reserved of " + ctx.vacancies() + ")", Map.of()));
        }
        return new Outcome(List.copyOf(out), compa, outOfBand, minor);
    }

    private static Finding missing(String key, LocalDate on) {
        return Finding.block("legal-parameter-missing", "Legal parameter " + key + " is not defined on " + on,
                Map.of("key", key));
    }
}
