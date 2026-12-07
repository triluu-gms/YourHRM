package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** US-PAY-074: personal tax code formats and the check digit ({@code [verify-legal]}). */
class TaxCodesTest {

    @Test
    void tenDigitCodesHaveACheckDigit() {
        assertThat(TaxCodes.problem("0100109106")).isEmpty();
        assertThat(TaxCodes.problem("0100109107")).contains(TaxCodes.INVALID_CHECK_DIGIT);
        assertThat(TaxCodes.problem("0100 109-106")).isEmpty();
        // a dependent unit: the first ten digits carry the check
        assertThat(TaxCodes.problem("0100109106-001")).isEmpty();
    }

    @Test
    void aCccdNumberIsThePersonalTaxCode() {
        assertThat(TaxCodes.problem("001090012345")).isEmpty();
        assertThat(TaxCodes.problem("000090012345")).contains(TaxCodes.INVALID_CCCD);
        assertThat(TaxCodes.problem("097090012345")).contains(TaxCodes.INVALID_CCCD);
    }

    @Test
    void missingAndMalformedCodes() {
        assertThat(TaxCodes.problem(null)).contains(TaxCodes.MISSING);
        assertThat(TaxCodes.problem("  ")).contains(TaxCodes.MISSING);
        assertThat(TaxCodes.problem("01001091A6")).contains(TaxCodes.INVALID_FORMAT);
        assertThat(TaxCodes.problem("12345")).contains(TaxCodes.INVALID_FORMAT);
    }
}
