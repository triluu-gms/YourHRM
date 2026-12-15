package vn.yourhrm.saas.internal.domain.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SignupRulesTest {

    @Test
    void theMstCheckDigitIsVerified() {
        // 010010007: 0*31+1*29+0+0+1*17+0+0+0+7*3 = 67, 67 mod 11 = 1, check digit 9
        assertThat(SignupRules.checkDigit("010010007")).isEqualTo(9);
        assertThat(SignupRules.validTaxCode("0100100079")).isTrue();
        assertThat(SignupRules.validTaxCode("0100100079-001")).isTrue();
        assertThat(SignupRules.validTaxCode("0100100078")).isFalse();
        assertThat(SignupRules.validTaxCode("010010007")).isFalse();
        assertThat(SignupRules.validTaxCode("001234567890")).isTrue();   // 12 digits: format only
        assertThat(SignupRules.taxCodeHead("0100100079-001")).isEqualTo("0100100079");
    }

    @Test
    void freeMailDomainsAndSlugs() {
        assertThat(SignupRules.freeDomain(SignupRules.domain("A@Gmail.com"))).isTrue();
        assertThat(SignupRules.freeDomain(SignupRules.domain("hr@acme.vn"))).isFalse();
        assertThat(SignupRules.slugBase("Công ty TNHH Đầu tư Á Châu")).isEqualTo("dau-tu-a-chau");
        assertThat(SignupRules.slugBase("CP")).isEqualTo("trial");
        assertThat(SignupRules.validEmail("x@y.vn")).isTrue();
        assertThat(SignupRules.validEmail("nope")).isFalse();
    }
}
