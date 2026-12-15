package vn.yourhrm.saas.internal.application.lifecycle;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** D-dev2-01: the owner-only switch of the full tenant export may be off in dev / test only. */
class ExportOwnerOnlyGuardTest {

    @Test
    void ownerOnlyIsAlwaysAccepted() {
        assertThatCode(() -> TenantExportService.requireOwnerOnlyOutsideDev(true, new MockEnvironment()))
                .doesNotThrowAnyException();
    }

    @Test
    void turningItOffOutsideDevOrTestRefusesToStart() {
        assertThatThrownBy(() -> TenantExportService.requireOwnerOnlyOutsideDev(false, new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("D-dev2-01");
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> TenantExportService.requireOwnerOnlyOutsideDev(false, prod))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void devAndTestMayTurnItOff() {
        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        assertThatCode(() -> TenantExportService.requireOwnerOnlyOutsideDev(false, dev)).doesNotThrowAnyException();
        MockEnvironment test = new MockEnvironment();
        test.setActiveProfiles("test");
        assertThatCode(() -> TenantExportService.requireOwnerOnlyOutsideDev(false, test)).doesNotThrowAnyException();
    }
}
