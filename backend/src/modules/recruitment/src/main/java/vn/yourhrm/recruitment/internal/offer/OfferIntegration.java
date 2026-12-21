package vn.yourhrm.recruitment.internal.offer;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * REC-INTEGRATE: the only writes of the offer slice to tables another slice owns. Application status belongs to the
 * pipeline slice (Dev2) and the requisition counters to the requisition slice (Dev1). At integration these calls move
 * to their services (a pipeline stage move with its {@code stage_history} row; the requisition's counter method); the
 * offer flow keeps calling the same three operations.
 */
@Component
class OfferIntegration {

    private final RecDb db;

    OfferIntegration(RecDb db) {
        this.db = db;
    }

    // REC-INTEGRATE (Dev2 pipeline): sending an offer moves the application to OFFERED (stage OFFER).
    void markOffered(UUID applicationId) {
        db.jdbc().sql("""
                        update rec.application set status = 'OFFERED', updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'""")
                .param("u", SelectionContexts.currentUser()).param("t", SelectionContexts.tenant())
                .param("id", applicationId).update();
    }

    // REC-INTEGRATE (Dev1 requisition): an accepted offer reserves a vacancy (BR-REC-047).
    void reserveVacancy(UUID requisitionId) {
        int n = db.jdbc().sql("""
                        update rec.requisition set reserved_count = reserved_count + 1, version = version + 1
                         where tenant_id = :t and id = :id and filled_count + reserved_count < vacancies""")
                .param("t", SelectionContexts.tenant()).param("id", requisitionId).update();
        if (n == 0) {
            throw ApiException.conflict("no-free-vacancy", "The requisition has no free vacancy left to reserve");
        }
    }

    // REC-INTEGRATE (Dev1 requisition): a reneged offer releases its reservation and reopens the vacancy.
    void releaseVacancy(UUID requisitionId) {
        db.jdbc().sql("""
                        update rec.requisition set reserved_count = reserved_count - 1, version = version + 1
                         where tenant_id = :t and id = :id and reserved_count > 0""")
                .param("t", SelectionContexts.tenant()).param("id", requisitionId).update();
    }
}
