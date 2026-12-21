package vn.yourhrm.saas.internal.application.whitelabel;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.application.whitelabel.DomainChecks.HostResult;

class WhiteLabelRulesTest {

    private final WhiteLabelSettings settings = new WhiteLabelSettings("yourhrm.vn", "edge.yourhrm.vn.",
            "_spf.yourhrm.vn", "yhrm1", "yhrm1._domainkey.yourhrm.vn", 14);

    @Test
    void contrastWithWhiteFollowsWcag() {
        assertThat(WhiteLabelService.contrastWithWhite("#000000")).isEqualByComparingTo("21.00");
        assertThat(WhiteLabelService.contrastWithWhite("#ffffff")).isEqualByComparingTo("1.00");
        // YourHRM blue 4.5:1-ish, a pale yellow far below 3:1
        assertThat(WhiteLabelService.contrastWithWhite("#1f6feb")).isGreaterThan(BigDecimal.valueOf(3));
        assertThat(WhiteLabelService.contrastWithWhite("#ffee88")).isLessThan(BigDecimal.valueOf(2));
        assertThat(WhiteLabelService.contrastWithWhite("#767676")).isEqualByComparingTo("4.54");
    }

    @Test
    void imagesAreRecognisedByTheirBytes() {
        assertThat(WhiteLabelService.imageType(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a}))
                .isEqualTo("image/png");
        assertThat(WhiteLabelService.imageType(new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0}))
                .isEqualTo("image/jpeg");
        assertThat(WhiteLabelService.imageType("RIFF....WEBPVP8 ".getBytes())).isEqualTo("image/webp");
        assertThat(WhiteLabelService.imageType("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes())).isNull();
    }

    @Test
    void hostStatesFollowDnsAndTheServedCertificate() {
        Instant now = Instant.parse("2026-12-21T00:00:00Z");
        HostResult noDns = new HostResult(true, false, Optional.empty(), "x");
        assertThat(DomainChecks.nextHostState("PENDING", "NONE", null, noDns, settings, now).status())
                .isEqualTo("PENDING");
        assertThat(DomainChecks.nextHostState("ACTIVE", "ISSUED", now, noDns, settings, now).status())
                .isEqualTo("FAILED");
        HostResult dnsOnly = new HostResult(true, true, Optional.empty(), null);
        assertThat(DomainChecks.nextHostState("PENDING", "NONE", null, dnsOnly, settings, now))
                .isEqualTo(new DomainChecks.HostState("VERIFIED", "PENDING", null));
        assertThat(DomainChecks.nextHostState("ACTIVE", "ISSUED", now, dnsOnly, settings, now).certStatus())
                .isEqualTo("FAILED");
        Instant soon = now.plus(Duration.ofDays(10));
        assertThat(DomainChecks.nextHostState("VERIFIED", "PENDING", now,
                new HostResult(true, true, Optional.of(soon), null), settings, now))
                .isEqualTo(new DomainChecks.HostState("ACTIVE", "EXPIRING", soon));
        assertThat(settings.edgeCname()).isEqualTo("edge.yourhrm.vn");
        assertThat(WhiteLabelSettings.host(" HR.Acme.VN.:443 ")).isEqualTo("hr.acme.vn");
    }
}
