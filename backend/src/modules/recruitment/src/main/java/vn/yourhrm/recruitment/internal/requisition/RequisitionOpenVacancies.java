package vn.yourhrm.recruitment.internal.requisition;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.OpenVacancies;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;

/** P6 from {@code rec.requisition}. */
@Component
class RequisitionOpenVacancies implements OpenVacancies {

    private final RequisitionStore store;

    RequisitionOpenVacancies(RequisitionStore store) {
        this.store = store;
    }

    @Override
    @RecTransactional(readOnly = true)
    public List<Vacancy> byOrgUnitAndPosition(UUID legalEntityId) {
        return store.vacancies(legalEntityId).stream()
                .map(v -> new Vacancy(v.orgUnitId(), v.positionId(), v.open(), v.acceptedNotStarted(),
                        v.requisitions()))
                .toList();
    }
}
