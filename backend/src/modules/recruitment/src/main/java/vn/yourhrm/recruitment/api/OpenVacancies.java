package vn.yourhrm.recruitment.api;

import java.util.List;
import java.util.UUID;

/**
 * BRD 05 P6: open vacancies and accepted-not-started per org unit × position (approved and on-hold requisitions), for
 * the org chart "vacant" display and workforce dashboards. Evaluated in the current {@code TenantContext}, without a
 * user permission check (system-to-system). Changes are signalled by {@link RequisitionStatusChanged}; modules below
 * Recruitment in the dependency order consume that event rather than calling this API.
 */
public interface OpenVacancies {

    /**
     * @param openVacancies      vacancies − filled − reserved
     * @param acceptedNotStarted reserved vacancies (accepted offers before the start date)
     * @param requisitions       number of live requisitions behind the figures
     */
    record Vacancy(UUID orgUnitId, UUID positionId, int openVacancies, int acceptedNotStarted, int requisitions) {
    }

    /** Every org unit × position with a live requisition; {@code legalEntityId} null = the whole tenant. */
    List<Vacancy> byOrgUnitAndPosition(UUID legalEntityId);
}
