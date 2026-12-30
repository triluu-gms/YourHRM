package vn.yourhrm.saas.internal.application.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

/** SAAS-P2C-03: the consent channel must fit the subject (NĐ 13 Art. 11: the record proves the context). */
class ConsentChannelTest {

    @Test
    void candidateChannelsOnlyForCandidatesAndEssOnlyForPersons() {
        for (String ok : new String[] {"CAREER_SITE", "CANDIDATE_PORTAL", "DPO", "PAPER"}) {
            assertThatCode(() -> ConsentService.requireChannel("CANDIDATE", ok)).doesNotThrowAnyException();
        }
        for (String ok : new String[] {"ESS", "DPO", "PAPER"}) {
            assertThatCode(() -> ConsentService.requireChannel("PERSON", ok)).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> ConsentService.requireChannel("CANDIDATE", "ESS")).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("channel-not-for-subject"));
        assertThatThrownBy(() -> ConsentService.requireChannel("PERSON", "CAREER_SITE"))
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("channel-not-for-subject"));
        assertThatThrownBy(() -> ConsentService.requireChannel("PERSON", "CANDIDATE_PORTAL"))
                .satisfies(e -> assertThat(((ApiException) e).status().value()).isEqualTo(422));
        assertThatThrownBy(() -> ConsentService.requireChannel("PERSON", "WEB"))
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("invalid-channel"));
        assertThatThrownBy(() -> ConsentService.requireChannel("PERSON", null))
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("invalid-channel"));
    }
}
