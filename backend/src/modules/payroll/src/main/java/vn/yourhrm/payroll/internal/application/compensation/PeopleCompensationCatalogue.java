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
 * warns on salaries outside the band.
 *
 * <p>Switched on by {@code yhrm.payroll.people-catalogue.enabled=true}. Off by default because it turns People's
 * "any code accepted" stub into real validation: tenants (and the sample data) must first have their allowance
 * components and pay scales in Payroll. The band check has no legal entity in the SPI, so the tenant-wide band is used.
 */
@Component
@ConditionalOnProperty(name = "yhrm.payroll.people-catalogue.enabled", havingValue = "true")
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
