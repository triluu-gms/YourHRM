package vn.yourhrm.recruitment.internal.offer;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;

/**
 * Placeholder for Payroll's simulation (D-rec-dev3-09): computes nothing. A GROSS offer echoes its base salary as the
 * gross estimate, a NET offer its agreed net as the net estimate; insurance, PIT and employer cost stay empty. The
 * stamp is the legal pack in force for the work location on the start date (read through the Legal Parameter
 * Service), override version 0, so an offer is always traceable to the parameters it was checked against.
 *
 * <p>The bean only with {@code yhrm.recruitment.offer-simulator=stub}; by default {@link PayrollOfferSimulator} asks
 * Payroll and falls back to this placeholder when Payroll cannot estimate (BR-REC-042, P2C).
 */
@Component
@ConditionalOnProperty(name = "yhrm.recruitment.offer-simulator", havingValue = "stub")
class StubOfferSimulator implements OfferSimulator {

    static final String ENGINE = "rec-stub-0";

    private final LegalParameters legal;

    StubOfferSimulator(LegalParameters legal) {
        this.legal = legal;
    }

    @Override
    public Result simulate(Request r) {
        var pack = legal.value(OfferChecks.MIN_WAGE_MONTHLY, new Scope(r.legalEntityId(), r.workLocationId()),
                        r.effectiveDate())
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing", "No legal parameter pack is "
                        + "in force on " + r.effectiveDate() + "; the offer cannot be simulated"));
        boolean net = "NET".equals(r.salaryBasis());
        return new Result(net ? null : r.baseSalaryAmount(), net ? r.agreedNetAmount() : null, null, null, null,
                pack.packId(), 0, r.effectiveDate(), ENGINE, false);
    }
}
