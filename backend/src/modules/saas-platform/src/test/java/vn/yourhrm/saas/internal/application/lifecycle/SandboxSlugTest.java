package vn.yourhrm.saas.internal.application.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SandboxSlugTest {

    static final String RULE = "^[a-z0-9][a-z0-9-]{1,40}[a-z0-9]$";

    @Test
    void theSandboxSlugKeepsTheSourceAndFitsTheSlugRule() {
        UUID id = UUID.fromString("0190f0a0-0000-7000-8000-00000000ab12");
        assertThat(SandboxService.slug("acme", id)).isEqualTo("acme-sbx-ab12").matches(RULE);
        String longSlug = "a".repeat(35) + "-bcdefg";
        assertThat(SandboxService.slug(longSlug, id)).matches(RULE).hasSizeLessThanOrEqualTo(42).endsWith("-sbx-ab12");
        assertThat(SandboxService.slug("a".repeat(33) + "-x-y", id)).matches(RULE).doesNotContain("--");
    }
}
