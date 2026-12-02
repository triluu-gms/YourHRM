package vn.yourhrm.payroll.internal.application.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.GrossUpSimulator;

/**
 * Payroll's implementation of People's {@link GrossUpSimulator} SPI (BR-PPL-041, US-PPL-043; BR-PAY-020): the monthly
 * gross base of an agreed net, from the payroll kernel. People then checks a NET salary record against the regional
 * minimum wage on that gross. The net scope is the fixed P1 one (R2-19): {@code netGuaranteedScope} (BR-PAY-021) is
 * Phase 2 and ignored. Empty when Payroll does not know the employment yet or cannot calculate (People falls back to
 * the contractual base).
 */
@Component
class PayrollGrossUpSimulator implements GrossUpSimulator {

    private final SimulationService simulations;

    PayrollGrossUpSimulator(SimulationService simulations) {
        this.simulations = simulations;
    }

    @Override
    public Optional<BigDecimal> grossForNet(UUID employmentId, BigDecimal agreedNet, List<String> netGuaranteedScope,
            LocalDate asOf) {
        return simulations.grossForNet(employmentId, agreedNet, asOf);
    }

    @Override
    public String toString() {
        return "Payroll gross-up (kernel, fixed net scope)";
    }
}
