package vn.yourhrm.recruitment.internal.opening;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * REC-P2C-03: adapter {@code none} when nothing is configured, {@code stub} only when asked for, and a production
 * profile refuses to start with the stub.
 */
class CaptchaAdapterTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ApplyGuard.NoCaptchaVerifier.class, ApplyGuard.StubCaptchaVerifier.class);

    @Test
    void noneIsTheDefaultAndAsksForNoToken() {
        runner.run(ctx -> {
            assertThat(ctx).hasSingleBean(ApplyGuard.CaptchaVerifier.class)
                    .hasSingleBean(ApplyGuard.NoCaptchaVerifier.class);
            assertThat(ctx.getBean(ApplyGuard.CaptchaVerifier.class).verify(null, "10.0.0.1")).isTrue();
        });
    }

    @Test
    void stubRunsInDevAndTest() {
        runner.withPropertyValues("yhrm.recruitment.captcha.adapter=stub", "spring.profiles.active=dev").run(ctx -> {
            assertThat(ctx).hasSingleBean(ApplyGuard.StubCaptchaVerifier.class);
            ApplyGuard.CaptchaVerifier v = ctx.getBean(ApplyGuard.CaptchaVerifier.class);
            assertThat(v.verify("ok", null)).isTrue();
            assertThat(v.verify("fail", null)).isFalse();
            assertThat(v.verify(null, null)).isFalse();
        });
    }

    @Test
    void productionRefusesTheStub() {
        for (String profile : new String[] {"prod", "Production"}) {
            runner.withPropertyValues("yhrm.recruitment.captcha.adapter=stub", "spring.profiles.active=" + profile)
                    .run(ctx -> assertThat(ctx).hasFailed().getFailure().rootCause()
                            .hasMessageContaining("REC-P2C-03"));
        }
    }

    @Test
    void productionStartsWithNone() {
        runner.withPropertyValues("spring.profiles.active=prod")
                .run(ctx -> assertThat(ctx).hasNotFailed().hasSingleBean(ApplyGuard.NoCaptchaVerifier.class));
    }
}
