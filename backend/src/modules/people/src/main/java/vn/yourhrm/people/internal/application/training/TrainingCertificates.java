package vn.yourhrm.people.internal.application.training;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Issues the certificate of a passed course into the person's certificates (BR-PPL-100 → BR-PPL-019).
 *
 * <p>PPL-INTEGRATE: Dev2 ppl-p2 owns {@code hr.certificate*} (BR-PPL-019 full); this writes only the baseline columns of
 * {@code hr.certificate}. Replace the insert with Dev2's certificate service when the branches are merged.
 */
@Component
public class TrainingCertificates {

    private final HrDb db;

    public TrainingCertificates(HrDb db) {
        this.db = db;
    }

    public UUID issue(UUID personId, String typeCode, String name, String issuer, LocalDate issueDate,
            LocalDate expiryDate, boolean safetyTraining) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.certificate (tenant_id, id, person_id, certificate_type_code, name, issuer,
                               issue_date, expiry_date, is_safety_training, created_by)
                        values (:t, :id, :p, :type, :name, :issuer, :issued, :expiry, :safety, :actor)""")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("p", personId)
                .param("type", typeCode).param("name", name).param("issuer", issuer).param("issued", issueDate)
                .param("expiry", expiryDate).param("safety", safetyTraining)
                .param("actor", TenantContext.current().userAccountId()).update();
        return id;
    }
}
