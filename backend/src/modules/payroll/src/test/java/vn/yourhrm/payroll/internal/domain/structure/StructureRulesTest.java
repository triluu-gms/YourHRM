package vn.yourhrm.payroll.internal.domain.structure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.ScaleType;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Candidate;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Criteria;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.LineSpec;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Resolution;

/** US-PAY-014 structure resolution and US-PAY-015 pay scale / band rules. */
class StructureRulesTest {

    static final UUID LE = UUID.fromString("018f0000-0000-7000-8000-000000000001");
    static final UUID OTHER_LE = UUID.fromString("018f0000-0000-7000-8000-000000000002");
    static final UUID GRADE = UUID.fromString("018f0000-0000-7000-8000-000000000003");
    static final LocalDate D = LocalDate.of(2027, 3, 1);

    static Candidate candidate(String code, int priority, Criteria c) {
        return new Candidate(UUID.randomUUID(), StructureRules.structure(code, code, c, priority,
                LocalDate.of(2027, 1, 1), null));
    }

    @Test
    void lowestPriorityThenMostSpecificWins() {
        Criteria who = new Criteria(LE, GRADE, "OFFICE", "VN", "DEFINITE", null);
        Candidate any = candidate("ANY", 100, null);
        Candidate le = candidate("LE_ONLY", 100, new Criteria(LE, null, null, null, null, null));
        Candidate leGrade = candidate("LE_GRADE", 100, new Criteria(LE, GRADE, null, null, null, null));
        Candidate expat = candidate("EXPAT", 10, new Criteria(LE, null, null, "EXPAT", null, null));
        Candidate urgent = candidate("URGENT", 50, new Criteria(null, null, "office", null, null, null));
        Resolution r = StructureRules.resolve(List.of(any, le, leGrade, expat, urgent), who, D);
        assertThat(r.winner()).isEqualTo(urgent);
        assertThat(r.matches()).extracting(c -> c.spec().code())
                .containsExactly("URGENT", "LE_GRADE", "LE_ONLY", "ANY");
        assertThat(r.ambiguous()).isFalse();
    }

    @Test
    void equalPriorityAndSpecificityIsAmbiguousAndOtherLegalEntitiesNeverMatch() {
        Criteria who = new Criteria(LE, null, "OFFICE", null, "DEFINITE", null);
        Candidate a = candidate("AA", 100, new Criteria(LE, null, null, null, null, null));
        Candidate b = candidate("BB", 100, new Criteria(null, null, null, null, "DEFINITE", null));
        Candidate other = candidate("OTHER", 1, new Criteria(OTHER_LE, null, null, null, null, null));
        Resolution r = StructureRules.resolve(List.of(b, a, other), who, D);
        assertThat(r.winner().spec().code()).isEqualTo("AA");
        assertThat(r.ambiguous()).isTrue();
        assertThat(StructureRules.resolve(List.of(other), who, D).winner()).isNull();
    }

    @Test
    void samePriorityStructuresThatCanApplyToOneEmployeeConflict() {
        Candidate le = candidate("LE_ONLY", 100, new Criteria(LE, null, null, null, null, null));
        Candidate grade = candidate("LE_GRADE", 100, new Criteria(LE, GRADE, null, null, null, null));
        Candidate other = candidate("OTHER", 100, new Criteria(OTHER_LE, GRADE, null, null, null, null));
        Candidate urgent = candidate("URGENT", 50, new Criteria(LE, null, null, null, null, null));
        // decision P6-01: a null criterion matches anything, so LE_ONLY and LE_GRADE can both apply
        assertThat(StructureRules.priorityConflict(grade.id(), grade.spec(), List.of(le, grade, other, urgent)))
                .map(c -> c.spec().code()).contains("LE_ONLY");
        assertThat(StructureRules.priorityConflict(other.id(), other.spec(), List.of(other, urgent))).isEmpty();
        // validity that does not overlap never conflicts (end dates exclusive)
        Candidate later = new Candidate(UUID.randomUUID(), StructureRules.structure("LATER", "x",
                new Criteria(LE, null, null, null, null, null), 100, LocalDate.of(2028, 1, 1), null));
        Candidate earlier = new Candidate(UUID.randomUUID(), StructureRules.structure("EARLIER", "x", null, 100,
                LocalDate.of(2027, 1, 1), LocalDate.of(2028, 1, 1)));
        assertThat(StructureRules.priorityConflict(later.id(), later.spec(), List.of(earlier))).isEmpty();
        assertThat(StructureRules.priorityConflict(later.id(), later.spec(), List.of(le))).isPresent();
    }

    @Test
    void datesBoundTheMatch() {
        Candidate later = new Candidate(UUID.randomUUID(), StructureRules.structure("LATER", "x", null, 1,
                LocalDate.of(2027, 4, 1), null));
        assertThat(StructureRules.resolve(List.of(later), new Criteria(LE, null, null, null, null, null), D)
                .winner()).isNull();
    }

    @Test
    void linesAreUniqueWithAnAmountOrAFormula() {
        UUID c = UUID.randomUUID();
        assertThatThrownBy(() -> StructureRules.lines(List.of(new LineSpec(c, BigDecimal.ONE, null, 1, true),
                new LineSpec(c, null, null, 2, true)))).extracting("code").isEqualTo("duplicate-line");
        assertThatThrownBy(() -> StructureRules.lines(List.of(new LineSpec(c, BigDecimal.ONE, UUID.randomUUID(), 1,
                true)))).extracting("code").isEqualTo("amount-or-formula");
        assertThatThrownBy(() -> StructureRules.lines(List.of(new LineSpec(c, new BigDecimal("-1"), null, 1, true))))
                .extracting("code").isEqualTo("invalid-amount");
    }

    @Test
    void scaleStepsAndBandsAreChecked() {
        assertThatThrownBy(() -> CompensationRules.scale("TBL", "x", null, "COEFFICIENT", null, null, null))
                .extracting("code").isEqualTo("base-required");
        assertThatThrownBy(() -> CompensationRules.scale("TBL", "x", null, "AMOUNT", "BASE", null, null))
                .extracting("code").isEqualTo("base-not-allowed");
        assertThatThrownBy(() -> CompensationRules.step(ScaleType.AMOUNT, null, "B1", 1, null, BigDecimal.ONE, null,
                D, null)).extracting("code").isEqualTo("step-amount-required");
        assertThatThrownBy(() -> CompensationRules.step(ScaleType.COEFFICIENT, null, "B1", 1, null,
                new BigDecimal("2.345678"), null, D, null)).extracting("code").isEqualTo("invalid-coefficient");
        assertThatThrownBy(() -> CompensationRules.band(GRADE, null, BigDecimal.TEN, new BigDecimal("20"),
                new BigDecimal("15"), D, null)).extracting("code").isEqualTo("invalid-band");
        assertThat(CompensationRules.step(ScaleType.COEFFICIENT, GRADE, "b2", 2, null, new BigDecimal("2.34"), 36,
                D, null).stepCode()).isEqualTo("B2");
    }
}
