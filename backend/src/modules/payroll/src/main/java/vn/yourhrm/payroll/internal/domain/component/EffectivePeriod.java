package vn.yourhrm.payroll.internal.domain.component;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Pattern A validity of a version (ADR-0024): {@code [validFrom, validTo)}, {@code validTo} exclusive, {@code null} =
 * open-ended. Mirrors the generated {@code valid_during daterange(valid_from, valid_to, '[)')} of the DDL.
 */
public record EffectivePeriod(LocalDate validFrom, LocalDate validTo) {

    public EffectivePeriod {
        if (validFrom == null) {
            throw Inputs.invalid("invalid-period", "The start date (validFrom) is required");
        }
        if (validTo != null && !validTo.isAfter(validFrom)) {
            throw Inputs.invalid("invalid-period", "The end date (validTo, exclusive) must be after the start date");
        }
    }

    public boolean isOpenEnded() {
        return validTo == null;
    }

    public boolean contains(LocalDate date) {
        return !date.isBefore(validFrom) && (validTo == null || date.isBefore(validTo));
    }

    public boolean overlaps(EffectivePeriod other) {
        boolean startsBeforeOtherEnds = other.validTo == null || validFrom.isBefore(other.validTo);
        boolean otherStartsBeforeThisEnds = validTo == null || other.validFrom.isBefore(validTo);
        return startsBeforeOtherEnds && otherStartsBeforeThisEnds;
    }

    /** This period ending (exclusively) on {@code end}. */
    public EffectivePeriod endingOn(LocalDate end) {
        return new EffectivePeriod(validFrom, end);
    }

    /** The single day {@code date}, i.e. {@code [date, date + 1)}. */
    public static EffectivePeriod ofDay(LocalDate date) {
        return new EffectivePeriod(date, date.plusDays(1));
    }

    /** A period given by its first and last day (both inclusive, as {@code pay.pay_period}). */
    public static EffectivePeriod ofInclusive(LocalDate first, LocalDate last) {
        return new EffectivePeriod(first, last.plusDays(1));
    }

    /** Whether every day of {@code other} lies in this period. */
    public boolean covers(EffectivePeriod other) {
        boolean startsInside = !other.validFrom.isBefore(validFrom);
        boolean endsInside = validTo == null || (other.validTo != null && !other.validTo.isAfter(validTo));
        return startsInside && endsInside;
    }

    /** The days this period shares with {@code other}, if any. */
    public Optional<EffectivePeriod> intersection(EffectivePeriod other) {
        LocalDate from = validFrom.isAfter(other.validFrom) ? validFrom : other.validFrom;
        LocalDate to = validTo == null ? other.validTo
                : other.validTo == null || validTo.isBefore(other.validTo) ? validTo : other.validTo;
        return to != null && !to.isAfter(from) ? Optional.empty() : Optional.of(new EffectivePeriod(from, to));
    }
}
