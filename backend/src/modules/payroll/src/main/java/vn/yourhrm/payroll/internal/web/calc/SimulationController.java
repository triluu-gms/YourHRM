package vn.yourhrm.payroll.internal.web.calc;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.calc.SimulationService;
import vn.yourhrm.payroll.internal.application.calc.SimulationService.Request;
import vn.yourhrm.payroll.internal.application.calc.SimulationService.SimulationView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Pay simulation of one employee for one pay period (US-PAY-043..054): lines per segment, the gross-to-net totals,
 * the gross-up of NET employees and the exceptions. Nothing is stored. Amounts in VND; dates ISO.
 */
@Entitled("module.pay")
@RestController
@RequestMapping("/api/v1/payroll/simulations")
class SimulationController {

    private final SimulationService simulations;

    SimulationController(SimulationService simulations) {
        this.simulations = simulations;
    }

    @PostMapping
    @RequiresPermission(PayrollPermissions.SIMULATION_RUN)
    public SimulationView simulate(@RequestBody Request req) {
        return simulations.simulate(req);
    }
}
