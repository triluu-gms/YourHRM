package vn.yourhrm.payroll.internal.application.run;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.SystemComponentNames;

/** FE-BUG-019: every component the run seeds as a system component has a real bilingual name, not its code. */
class SystemComponentNamesTest {

    @Test
    void everySeededSystemComponentHasABilingualName() {
        assertThat(RunCalculator.SYSTEM_COMPONENTS.keySet()).allSatisfy(code -> {
            assertThat(SystemComponentNames.known(code)).as(code).isTrue();
            SystemComponentNames.Name n = SystemComponentNames.of(code);
            assertThat(n.vi()).as(code).isNotBlank().isNotEqualTo(code);
            assertThat(n.en()).as(code).isNotBlank().isNotEqualTo(code);
        });
    }

    @Test
    void namesMatchTheKernelLinesShownBySimulation() {
        assertThat(SystemComponentNames.of(KernelCodes.BASE_SALARY).vi()).isEqualTo("Lương cơ bản theo ngày công");
        assertThat(SystemComponentNames.of(KernelCodes.HI_EE).vi()).isEqualTo("BHYT người lao động");
        // FE-BUG-035: the kernel's insurance lines carry the same names as the run and the payslip
        assertThat(SystemComponentNames.of(KernelCodes.SI_EE).vi()).isEqualTo("BHXH người lao động");
        assertThat(SystemComponentNames.of(KernelCodes.OA_OD_ER).vi())
                .isEqualTo("BH tai nạn lao động, bệnh nghề nghiệp");
        assertThat(SystemComponentNames.of("TENANT_CODE")).isEqualTo(new SystemComponentNames.Name("TENANT_CODE",
                "TENANT_CODE"));
    }
}
