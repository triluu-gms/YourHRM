package vn.yourhrm.payroll.internal.application.compensation;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.application.compensation.CompensationQueryService.PayBand;
import vn.yourhrm.people.api.CompensationCatalogue;

/**
 * Payroll's implementation of People's {@link CompensationCatalogue} SPI (IN-17, IF-PAY-P-01/P-02, US-PAY-016): once
 * registered, People refuses salary records naming an allowance component or pay scale Payroll does not define, and
 * warns on salaries outside the band; expense types reimbursed through payroll must name an active, non-system EARNING
 * component (PAY-P2C-07, 422 {@code unknown-pay-component}).
 *
 * <p>On by default (decision 2026-12-02); {@code yhrm.payroll.people-catalogue.enabled=false} switches it off and
 * People falls back to its "any code accepted" stub. Tenants (and the sample data) must therefore have their allowance
 * components and pay scales in Payroll before People records salaries naming them. The band check has no legal entity
 * in the SPI, so the tenant-wide band is used.
 */
@Component
@ConditionalOnProperty(name = "yhrm.payroll.people-catalogue.enabled", havingValue = "true", matchIfMissing = true)
class PeopleCompensationCatalogue implements CompensationCatalogue {

    private final CompensationQueryService query;

    PeopleCompensationCatalogue(CompensationQueryService query) {
        this.query = query;
    }

    @Override
    public boolean isAllowanceComponent(String componentCode, LocalDate asOf) {
        return query.isAllowanceComponent(componentCode, asOf);
    }

    @Override
    public boolean isReimbursementComponent(String componentCode, LocalDate asOf) {
        return query.isReimbursementComponent(componentCode, asOf);
    }

    @Override
    public boolean isPayScale(String payScaleCode, String stepCode, LocalDate asOf) {
        return query.isPayScale(payScaleCode, stepCode, asOf);
    }

    @Override
    public Optional<Band> band(String payScaleCode, String stepCode, UUID gradeId, LocalDate asOf) {
        return query.band(payScaleCode, stepCode, gradeId, null, asOf)
                .map((PayBand b) -> new Band(b.min(), b.max(), b.source()));
    }

    @Override
    public String toString() {
        return "Payroll compensation catalogue (pay components, pay scales, grade bands)";
    }
}
