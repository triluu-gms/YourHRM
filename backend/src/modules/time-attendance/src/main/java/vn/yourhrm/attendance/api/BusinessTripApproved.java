package vn.yourhrm.attendance.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code att.BusinessTripApproved} (ATT-P-08, BR-ATT-070): a business trip was approved, or an approved trip was
 * cancelled. T&amp;A is the single owner of business trips (R2-02 §5 #6); People computes per diem and expenses from
 * it. No P3 value; the destination is the free text the employee entered.
 *
 * @param status APPROVED or CANCELLED
 * @param retro  a day of the trip lies in a CLOSED / LOCKED attendance period
 */
public record BusinessTripApproved(
        UUID tenantId,
        UUID legalEntityId,
        UUID tripId,
        UUID employmentId,
        UUID personId,
        LocalDate startDate,
        LocalDate endDate,
        String startPart,
        String endPart,
        BigDecimal durationDays,
        String destination,
        boolean overseas,
        String countryCode,
        UUID costCentreId,
        String projectCode,
        String status,
        boolean retro) implements AttendanceEvent {

    public static final String TYPE = "att.BusinessTripApproved";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "business_trip";
    }

    @Override
    public UUID aggregateId() {
        return tripId;
    }

    @Override
    public LocalDate effectiveDate() {
        return startDate;
    }
}
