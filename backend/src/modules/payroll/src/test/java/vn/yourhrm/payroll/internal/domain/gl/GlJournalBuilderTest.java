package vn.yourhrm.payroll.internal.domain.gl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.Journal;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.JournalLine;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;
import vn.yourhrm.shared.common.error.ApiException;

/** US-PAY-101: mapping resolution, balanced journal, negative lines, segments and unmapped exceptions. */
class GlJournalBuilderTest {

    static final UUID LE = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final UUID OTHER_LE = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    static final UUID CC1 = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    static final UUID CC2 = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
    static final UUID OU = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    static final LocalDate D = LocalDate.of(2027, 1, 31);

    static GlMapping m(UUID le, String code, String cat, String dr, String cr, Map<String, String> seg) {
        return new GlMapping(UUID.randomUUID(), le, UUID.randomUUID(), code, cat, "TT200", dr, cr, seg,
                LocalDate.of(2026, 1, 1), null);
    }

    static ResultLine l(String code, String kind, String amount, String cat, UUID cc) {
        return new ResultLine(UUID.randomUUID(), code, kind, new BigDecimal(amount), cat, cc, OU);
    }

    static final List<GlMapping> MAPPINGS = List.of(
            m(null, "BASE_SALARY", "ANY", "642", "334", null),
            m(null, "BASE_SALARY", "DIRECT", "622", "334", null),
            m(LE, "BASE_SALARY", "SELLING", "6411", "334", null),
            m(OTHER_LE, "BASE_SALARY", "ANY", "999", "334", null),
            m(null, "SI_EE", "ANY", "334", "3383", null),
            m(null, "SI_ER", "ANY", "642", "3383", Map.of("cost_centre", "BOTH", "org_unit", "DEBIT")),
            m(null, "PIT", "ANY", "334", "3335", null));

    @Test
    void resolvesLegalEntityAndCategoryBeforeTenantAndAny() {
        assertThat(GlMapping.resolve(MAPPINGS, "BASE_SALARY", LE, "SELLING", D).orElseThrow().debitAccount())
                .isEqualTo("6411");
        assertThat(GlMapping.resolve(MAPPINGS, "BASE_SALARY", LE, "DIRECT", D).orElseThrow().debitAccount())
                .isEqualTo("622");
        assertThat(GlMapping.resolve(MAPPINGS, "BASE_SALARY", LE, "ADMIN", D).orElseThrow().debitAccount())
                .isEqualTo("642");
        assertThat(GlMapping.resolve(MAPPINGS, "BASE_SALARY", OTHER_LE, "DIRECT", D).orElseThrow()
                .debitAccount()).isEqualTo("999");
        assertThat(GlMapping.resolve(MAPPINGS, "BASE_SALARY", LE, null, LocalDate.of(2025, 12, 31))).isEmpty();
    }

    @Test
    void journalIsBalancedAggregatedAndReportsUnmapped() {
        Journal j = GlJournalBuilder.build(LE, D, MAPPINGS, List.of(
                l("BASE_SALARY", "EARNING", "20000000", "DIRECT", CC1),
                l("BASE_SALARY", "EARNING", "10000000", "DIRECT", CC1),
                l("BASE_SALARY", "EARNING", "15000000", "ADMIN", CC2),
                l("SI_EE", "EMPLOYEE_CONTRIBUTION", "2400000", "DIRECT", CC1),
                l("SI_ER", "EMPLOYER_CONTRIBUTION", "5250000", "DIRECT", CC1),
                l("PIT", "TAX", "-300000", null, CC1),
                l("MEAL", "ALLOWANCE", "730000", "DIRECT", CC1),
                l("MEAL", "ALLOWANCE", "730000", "DIRECT", CC2),
                l("NET_PAY", "NET", "27000000", null, CC1),
                l("OT_HOURS", "INFORMATION", "12", null, CC1),
                l("BASE_SALARY", "EARNING", "0", "DIRECT", CC1)));

        assertThat(j.balanced()).isTrue();
        assertThat(j.exportable()).isFalse();
        assertThat(j.totalDebit()).isEqualByComparingTo("52950000");
        assertThat(j.unmapped()).singleElement().satisfies(u -> {
            assertThat(u.componentCode()).isEqualTo("MEAL");
            assertThat(u.lines()).isEqualTo(2);
            assertThat(u.amount()).isEqualByComparingTo("1460000");
        });
        List<JournalLine> lines = j.lines();
        // debits first, by account
        assertThat(lines).extracting(JournalLine::accountCode).containsExactly("3335", "334", "622", "642", "642",
                "334", "334", "3383", "3383");
        JournalLine direct = lines.get(2);
        assertThat(direct.debit()).isEqualByComparingTo("30000000");
        assertThat(direct.costCentreId()).isEqualTo(CC1);
        assertThat(direct.orgUnitId()).isNull();
        // PIT refund: Dr 3335 / Cr 334
        assertThat(lines).filteredOn(x -> x.accountCode().equals("3335")).singleElement()
                .satisfies(x -> assertThat(x.credit()).isEqualByComparingTo("0"))
                .satisfies(x -> assertThat(x.debit()).isEqualByComparingTo("300000"));
        // SI_ER: cost centre on both sides, org unit on the debit side only
        JournalLine erCredit = lines.stream().filter(x -> x.accountCode().equals("3383")
                && x.componentCode().equals("SI_ER")).findFirst().orElseThrow();
        assertThat(erCredit.costCentreId()).isEqualTo(CC1);
        assertThat(erCredit.orgUnitId()).isNull();
        JournalLine erDebit = lines.stream().filter(x -> x.accountCode().equals("642")
                && x.componentCode().equals("SI_ER")).findFirst().orElseThrow();
        assertThat(erDebit.orgUnitId()).isEqualTo(OU);
        // credit side of pay carries no cost centre by default
        assertThat(lines).filteredOn(x -> x.componentCode().equals("BASE_SALARY") && x.credit().signum() > 0)
                .allSatisfy(x -> assertThat(x.costCentreId()).isNull());
    }

    @Test
    void mappingValidation() {
        assertThatThrownBy(() -> m(null, "X", "ANY", "334", "334", null)).isInstanceOf(ApiException.class)
                .hasMessageContaining("differ");
        assertThatThrownBy(() -> m(null, "X", "R&D", "622", "334", null)).hasMessageContaining("cost category");
        assertThatThrownBy(() -> m(null, "X", "ANY", "", "334", null)).hasMessageContaining("required");
        assertThatThrownBy(() -> m(null, "X", "ANY", "622", "334", Map.of("project", "DEBIT")))
                .hasMessageContaining("Segment");
        assertThatThrownBy(() -> new GlMapping(null, null, null, "X", null, null, "622", "334", null,
                D, D)).hasMessageContaining("end after");
    }
}
