package vn.yourhrm.recruitment.internal.offer;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.api.PayCostEstimates;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * The offer simulation through Payroll's stateless pay cost estimate (C17, IF-PAY-P-15, BR-REC-042; P2C replaces
 * the placeholder of D-rec-dev3-09). Payroll is the only calculator: a GROSS offer gets its net, a NET offer is
 * grossed up by the payroll kernel with the legal values in force at the start date for the work location.
 *
 * <p>The stamp: the legal pack Payroll used for the PIT schedule (else the pack of the minimum wage of the work
 * location, like the placeholder), override version 0 (Payroll's estimate does not expose the override set version,
 * see the P2C report) and engine {@code pay-<kernel release>}.
 *
 * <p>When Payroll cannot estimate (no region known for the location, a legal parameter missing: 422 from Payroll) the
 * offer still gets the placeholder stamp of {@link StubOfferSimulator} and the {@code simulation-unavailable} warning,
 * so a missing Payroll set-up never blocks an offer silently.
 */
@Component
@ConditionalOnProperty(name = "yhrm.recruitment.offer-simulator", havingValue = "payroll", matchIfMissing = true)
class PayrollOfferSimulator implements OfferSimulator {

    static final String ENGINE_PREFIX = "pay-";
    private static final Logger LOG = LoggerFactory.getLogger(PayrollOfferSimulator.class);

    private final ObjectProvider<PayCostEstimates> payroll;
    private final LegalParameters legal;
    private final StubOfferSimulator fallback;

    PayrollOfferSimulator(ObjectProvider<PayCostEstimates> payroll, LegalParameters legal) {
        this.payroll = payroll;
        this.legal = legal;
        this.fallback = new StubOfferSimulator(legal);
    }

    @Override
    public Result simulate(Request r) {
        PayCostEstimates estimates = payroll.getIfAvailable();
        if (estimates == null) {
            return fallback.simulate(r);
        }
        boolean net = "NET".equals(r.salaryBasis());
        PayCostEstimates.Estimate e;
        try {
            e = estimates.estimate(new PayCostEstimates.Request(net ? "NET" : "GROSS",
                    net ? r.agreedNetAmount() : r.baseSalaryAmount(), List.of(), null, r.legalEntityId(),
                    r.workLocationId(), null, null, null, null, null, r.effectiveDate()));
        } catch (ApiException ex) {
            // codes only: the amounts never reach the log
            LOG.info("Payroll cannot estimate the offer ({}); placeholder stamp", ex.code());
            return fallback.simulate(r);
        }
        var pack = e.legalPackId() != null ? e.legalPackId()
                : legal.value(OfferChecks.MIN_WAGE_MONTHLY, new Scope(r.legalEntityId(), r.workLocationId()),
                                r.effectiveDate()).map(LegalParameters.Value::packId)
                        .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing", "No legal parameter "
                                + "pack is in force on " + r.effectiveDate() + "; the offer cannot be simulated"));
        return new Result(e.gross(), e.net(), e.employeeInsurance(), e.pit(), e.employerCost(), pack, 0,
                r.effectiveDate(), ENGINE_PREFIX + e.engineVersion(), true);
    }
}
