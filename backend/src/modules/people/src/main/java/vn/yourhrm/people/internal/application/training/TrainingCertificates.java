package vn.yourhrm.people.internal.application.training;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.application.profile.CertificateService;
import vn.yourhrm.people.internal.application.profile.CertificateService.CertificateData;
import vn.yourhrm.people.internal.application.profile.ProfileKeys;

/**
 * Issues the certificate of a passed course into the person's certificates (BR-PPL-100 → BR-PPL-019), through the
 * certificate service so status, expiry alerts and the {@code CertificateChanged} event apply (source TRAINING).
 */
@Component
public class TrainingCertificates {

    private final CertificateService certificates;
    private final PersonSupport support;

    public TrainingCertificates(CertificateService certificates, PersonSupport support) {
        this.certificates = certificates;
        this.support = support;
    }

    /** The certificate type a course issues must be an active value of list CERTIFICATE_TYPE; null stays null. */
    public String certificateType(String code) {
        return support.code(ProfileKeys.CL_CERTIFICATE_TYPE, code, support.today());
    }

    public UUID issue(UUID personId, String typeCode, String name, String issuer, LocalDate issueDate,
            LocalDate expiryDate, boolean safetyTraining) {
        return certificates.addTrusted(personId,
                new CertificateData(typeCode, name, issuer, null, issueDate, expiryDate, safetyTraining), "TRAINING")
                .id();
    }
}
