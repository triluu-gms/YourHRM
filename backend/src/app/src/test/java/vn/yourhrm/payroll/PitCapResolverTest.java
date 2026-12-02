package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import vn.yourhrm.payroll.internal.application.pit.PitCapResolver;
import vn.yourhrm.payroll.internal.application.pit.PitCapResolver.Resolved;
import vn.yourhrm.payroll.internal.domain.component.PitCapPeriod;
import vn.yourhrm.payroll.internal.domain.component.PitTreatment;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.AmountCap;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.FullyTaxable;
import vn.yourhrm.payroll.internal.domain.pit.PitExemption.TaxableShareOfOtherIncome;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * BR-PAY-003 (US-PAY-012): cap resolution through the {@link LegalParameters} port as of the period date, fail
 * closed. Uses a dated fake (the shared test stand-in has no dates).
 */
class PitCapResolverTest {

    static final UUID PACK = UUID.fromString("00000000-0000-7000-8000-00000000b003");

    /** A dated fake: key -> (valid from -> value); records the lookups. */
    static final class DatedLps implements LegalParameters {
        final Map<String, Map<LocalDate, Object>> values = new HashMap<>();
        final List<String> lookups = new ArrayList<>();

        DatedLps put(String key, LocalDate from, Object value) {
            values.computeIfAbsent(key, k -> new HashMap<>()).put(from, value);
            return this;
        }

        @Override
        public Optional<Value> value(String key, Scope scope, LocalDate asOf) {
            lookups.add(key + "@" + asOf);
            return values.getOrDefault(key, Map.of()).entrySet().stream().filter(e -> !e.getKey().isAfter(asOf))
                    .max(Map.Entry.comparingByKey()).map(e -> new Value(e.getValue(), PACK, 7, false));
        }

        @Override
        public Optional<MapEntry> mapEntry(String key, String rowKey, Scope scope, LocalDate asOf) {
            return Optional.empty();
        }

        @Override
        public Optional<MapEntry> mapEntry(String key, String rowKey, Scope scope, LocalDate asOf, long v) {
            return Optional.empty();
        }
    }

    static PitCapResolver resolver(LegalParameters lps) {
        DefaultListableBeanFactory f = new DefaultListableBeanFactory();
        if (lps != null) {
            f.registerSingleton("lps", lps);
        }
        return new PitCapResolver(f.getBeanProvider(LegalParameters.class));
    }

    static String problem(Runnable r) {
        try {
            r.run();
        } catch (ApiException e) {
            assertThat(e.status().value()).isEqualTo(422);
            return e.code();
        }
        throw new AssertionError("no problem raised");
    }

    static final LocalDate JAN = LocalDate.of(2026, 1, 31);
    static final LocalDate JUL = LocalDate.of(2026, 7, 31);

    @Test
    void theLegalCapIsReadAsOfThePeriodDate() {
        DatedLps lps = new DatedLps().put(PitCapKeys.MEAL_MONTHLY, LocalDate.of(2020, 1, 1), 730000)
                .put(PitCapKeys.MEAL_MONTHLY, LocalDate.of(2026, 7, 1), new BigDecimal("1000000"));
        PitCapResolver r = resolver(lps);
        Resolved jan = r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, null, PitCapPeriod.MONTH,
                Scope.tenant(), JAN);
        Resolved jul = r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, null, PitCapPeriod.MONTH,
                Scope.tenant(), JUL);
        assertThat(jan.rule()).isEqualTo(new AmountCap(new BigDecimal("730000"), PitCapPeriod.MONTH));
        assertThat(jul.rule()).isEqualTo(new AmountCap(new BigDecimal("1000000"), PitCapPeriod.MONTH));
        assertThat(jan.capSource()).isEqualTo("LEGAL");
        assertThat(jan.packId()).isEqualTo(PACK);
        assertThat(jan.packVersion()).isEqualTo(7L);
        assertThat(lps.lookups).containsExactly(PitCapKeys.MEAL_MONTHLY + "@" + JAN, PitCapKeys.MEAL_MONTHLY + "@" + JUL);
    }

    @Test
    void keyAndAmountCombineToTheLower() {
        PitCapResolver r = resolver(new DatedLps().put(PitCapKeys.MEAL_MONTHLY, LocalDate.of(2020, 1, 1), 730000));
        Resolved res = r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, new BigDecimal("600000"),
                PitCapPeriod.MONTH, Scope.tenant(), JAN);
        assertThat(res.rule()).isEqualTo(new AmountCap(new BigDecimal("600000"), PitCapPeriod.MONTH));
        assertThat(res.capSource()).isEqualTo("LOWER_OF_LEGAL_AND_COMPANY");
        assertThat(res.legalValue()).isEqualByComparingTo("730000");
    }

    @Test
    void aCompanyAmountNeedsNoLegalParameterService() {
        Resolved res = resolver(null).resolve(PitTreatment.PARTIAL_EXEMPT, null, new BigDecimal("1000000"),
                PitCapPeriod.MONTH, Scope.tenant(), JAN);
        assertThat(res.rule()).isEqualTo(new AmountCap(new BigDecimal("1000000"), PitCapPeriod.MONTH));
        assertThat(res.capSource()).isEqualTo("COMPANY");
        assertThat(res.packId()).isNull();
    }

    @Test
    void taxableNeedsNoLookup() {
        DatedLps lps = new DatedLps();
        assertThat(resolver(lps).resolve(PitTreatment.TAXABLE, null, null, null, Scope.tenant(), null).rule())
                .isInstanceOf(FullyTaxable.class);
        assertThat(lps.lookups).isEmpty();
    }

    @Test
    void housingReadsThePercentage() {
        Resolved res = resolver(new DatedLps().put(PitCapKeys.HOUSING_TAXABLE_MAX_PCT, LocalDate.of(2020, 1, 1), 15))
                .resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.HOUSING_TAXABLE_MAX_PCT, null, PitCapPeriod.MONTH,
                        Scope.tenant(), JAN);
        assertThat(res.rule()).isEqualTo(new TaxableShareOfOtherIncome(new BigDecimal("15")));
        assertThat(res.capSource()).isEqualTo("TAXABLE_SHARE");
    }

    @Test
    void failsClosedWhenTheKeyIsMissing() {
        // defined only from July: missing in January
        PitCapResolver r = resolver(new DatedLps().put(PitCapKeys.UNIFORM_YEARLY, LocalDate.of(2026, 7, 1), 5000000));
        assertThat(problem(() -> r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.UNIFORM_YEARLY, null,
                PitCapPeriod.YEAR, Scope.tenant(), JAN))).isEqualTo("legal-parameter-missing");
        // no Legal Parameter Service at all
        assertThat(problem(() -> resolver(null).resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.UNIFORM_YEARLY, null,
                PitCapPeriod.YEAR, Scope.tenant(), JAN))).isEqualTo("legal-parameter-missing");
        // even with a company amount: the legal ceiling cannot be skipped
        assertThat(problem(() -> resolver(null).resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.UNIFORM_YEARLY,
                BigDecimal.ONE, PitCapPeriod.YEAR, Scope.tenant(), JAN))).isEqualTo("legal-parameter-missing");
    }

    @Test
    void failsClosedOnAValueThatIsNotANumber() {
        PitCapResolver r = resolver(new DatedLps().put(PitCapKeys.MEAL_MONTHLY, LocalDate.of(2020, 1, 1), "lots")
                .put(PitCapKeys.UNIFORM_YEARLY, LocalDate.of(2020, 1, 1), Map.of("amount", 5000000)));
        assertThat(problem(() -> r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.MEAL_MONTHLY, null,
                PitCapPeriod.MONTH, Scope.tenant(), JAN))).isEqualTo("legal-parameter-invalid");
        assertThat(problem(() -> r.resolve(PitTreatment.PARTIAL_EXEMPT, PitCapKeys.UNIFORM_YEARLY, null,
                PitCapPeriod.YEAR, Scope.tenant(), JAN))).isEqualTo("legal-parameter-invalid");
    }

    @Test
    void theDateIsRequiredForACap() {
        assertThat(problem(() -> resolver(new DatedLps()).resolve(PitTreatment.PARTIAL_EXEMPT, null, BigDecimal.TEN,
                PitCapPeriod.MONTH, Scope.tenant(), null))).isEqualTo("date-required");
    }
}
