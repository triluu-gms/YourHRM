package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.CompensationCatalogue;

/**
 * Payroll's salary band of a grade (C16, BR-REC-003/010), read through the published
 * {@link CompensationCatalogue} SPI that Payroll implements. Without Payroll no band is known.
 */
@Component
public class SalaryBands {

    /** Band bounds in VND; either may be null. */
    public record Band(BigDecimal min, BigDecimal max) {

        /** Midpoint of a closed band, else the one known bound, else empty. */
        public Optional<BigDecimal> midpoint() {
            if (min != null && max != null) {
                return Optional.of(min.add(max).divide(BigDecimal.TWO, 0, RoundingMode.HALF_UP));
            }
            return Optional.ofNullable(min != null ? min : max);
        }

        /** Does [from, to] stay inside the band? A missing bound does not constrain. */
        public boolean contains(BigDecimal from, BigDecimal to) {
            boolean lowOk = min == null || from == null || from.compareTo(min) >= 0;
            boolean highOk = max == null || to == null || to.compareTo(max) <= 0;
            boolean lowUnderMax = max == null || from == null || from.compareTo(max) <= 0;
            boolean highOverMin = min == null || to == null || to.compareTo(min) >= 0;
            return lowOk && highOk && lowUnderMax && highOverMin;
        }
    }

    private final ObjectProvider<CompensationCatalogue> catalogue;

    SalaryBands(ObjectProvider<CompensationCatalogue> catalogue) {
        this.catalogue = catalogue;
    }

    public Optional<Band> ofGrade(UUID gradeId, LocalDate asOf) {
        if (gradeId == null) {
            return Optional.empty();
        }
        CompensationCatalogue c = catalogue.getIfAvailable(() -> CompensationCatalogue.NONE);
        return c.band(null, null, gradeId, asOf).filter(b -> b.min() != null || b.max() != null)
                .map(b -> new Band(b.min(), b.max()));
    }
}
