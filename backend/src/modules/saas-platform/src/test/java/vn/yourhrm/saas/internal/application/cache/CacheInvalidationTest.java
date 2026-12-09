package vn.yourhrm.saas.internal.application.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CacheInvalidationTest {

    @Test
    void encodesAndDecodes() {
        UUID t = UUID.randomUUID();
        CacheInvalidation i = new CacheInvalidation(CacheInvalidation.Kind.LEGAL_OVERRIDES, t);
        assertThat(CacheInvalidation.decode(i.encode())).contains(i);
        assertThat(CacheInvalidation.decode("LEGAL_PACKS")).contains(CacheInvalidation.packs());
        assertThat(CacheInvalidation.decode("NOPE:x")).isEmpty();
        assertThat(CacheInvalidation.decode("TOGGLES")).isEmpty();
        assertThatThrownBy(() -> new CacheInvalidation(CacheInvalidation.Kind.LEGAL_PACKS, t))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
