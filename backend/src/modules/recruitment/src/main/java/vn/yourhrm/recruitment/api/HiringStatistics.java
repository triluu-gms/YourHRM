package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * P14 (C-14) hiring statistics for People's labour-usage reporting and P16 usage metrics for SaaS billing / quotas.
 * Aggregates only, never a candidate. In-process callers without a user get the whole tenant; with a user the
 * caller's {@code rec.hiring_report.view} scope applies.
 */
public interface HiringStatistics {

    /** Hires (People accepted the hand-off) in {@code [from, to)} grouped by month and the listed attributes. */
    List<HireCount> hires(LocalDate from, LocalDate to);

    /** Current usage of the tenant. */
    Usage usage();

    record HireCount(String month, UUID legalEntityId, String genderCode, String nationalityCode,
            String contractTypeCode, long hires) {
    }

    record Usage(long activeOpenings, long livePostings, long candidatesStored, long parsedFiles) {
    }
}
