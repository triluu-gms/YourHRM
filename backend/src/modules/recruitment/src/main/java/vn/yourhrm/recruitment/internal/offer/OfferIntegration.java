package vn.yourhrm.recruitment.internal.offer;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationStages;
import vn.yourhrm.recruitment.internal.requisition.RequisitionVacancies;

/**
 * The offer flow's effects on the other parts of the module: the application moves to OFFERED in the OFFER stage
 * ({@link ApplicationStages}, with its stage history) and the requisition's reservation (BR-REC-047) goes through
 * {@link RequisitionVacancies}.
 */
@Component
class OfferIntegration {

    private final ApplicationStages stages;
    private final RequisitionVacancies vacancies;

    OfferIntegration(ApplicationStages stages, RequisitionVacancies vacancies) {
        this.stages = stages;
        this.vacancies = vacancies;
    }

    /** Sending an offer moves an ACTIVE application to OFFERED (stage OFFER); a later version changes nothing. */
    void markOffered(UUID applicationId) {
        if (status(applicationId).equals("ACTIVE")) {
            stages.markOffered(applicationId, SelectionContexts.currentUser());
        }
    }

    /** An accepted offer reserves a vacancy (BR-REC-047); 409 {@code no-vacancy-left} when none is free. */
    void reserveVacancy(UUID requisitionId) {
        vacancies.reserve(requisitionId);
    }

    /** A reneged offer releases its reservation and reopens the vacancy. */
    void releaseVacancy(UUID requisitionId) {
        if (vacancies.counters(requisitionId).reserved() > 0) {
            vacancies.releaseReservation(requisitionId);
        }
    }

    private String status(UUID applicationId) {
        return stages.status(applicationId);
    }
}
