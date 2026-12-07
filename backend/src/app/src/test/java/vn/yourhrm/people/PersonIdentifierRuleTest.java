package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.person.PersonRules;
import vn.yourhrm.shared.common.error.ApiException;

/** BR-PPL-001 / US-PPL-003: a new person needs a CCCD / CMND, or a passport with its nationality. */
class PersonIdentifierRuleTest {

    static void ok(String type, String id, String passport, String nationality) {
        assertThatCode(() -> PersonRules.requireIdentifier(type, id, passport, nationality)).doesNotThrowAnyException();
    }

    static void rejected(String type, String id, String passport, String nationality) {
        assertThatThrownBy(() -> PersonRules.requireIdentifier(type, id, passport, nationality))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo("identifier-required"));
    }

    @Test
    void aCccdOrCmndIsEnoughForAVietnameseCitizen() {
        ok("CCCD", "001090000001", null, "VN");
        ok("CMND", "123456789", null, null);
    }

    @Test
    void aPassportNeedsItsNationality() {
        ok("PASSPORT", "B1234567", null, "VN");
        ok("CCCD", null, "B1234567", "JP");          // wizard: passport in its own field, type left at its default
        rejected("PASSPORT", "B1234567", null, null);
        rejected(null, null, "B1234567", " ");
    }

    @Test
    void aForeignNationalNeedsAPassport() {
        rejected("CCCD", "001090000001", null, "JP");
        ok("PASSPORT", "TR998877", null, "JP");
    }

    @Test
    void withoutACccdOrPassportThereIsNothingToBlockOn() {
        rejected(null, null, null, "VN");
        rejected("CCCD", "  ", null, "VN");
        rejected(null, "001090000001", null, "VN");   // a number without its type
    }
}
