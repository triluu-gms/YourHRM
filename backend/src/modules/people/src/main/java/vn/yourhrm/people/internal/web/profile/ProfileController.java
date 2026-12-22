package vn.yourhrm.people.internal.web.profile;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.profile.CertificateService;
import vn.yourhrm.people.internal.application.profile.CertificateService.CertificateData;
import vn.yourhrm.people.internal.application.profile.CertificateService.CertificateView;
import vn.yourhrm.people.internal.application.profile.CertificateService.Expiring;
import vn.yourhrm.people.internal.application.profile.CertificateService.SafetyGap;
import vn.yourhrm.people.internal.application.profile.CertificateService.SafetyStatus;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService.ContactData;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService.ContactView;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService.LegacyNote;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService.Missing;
import vn.yourhrm.people.internal.application.profile.IdentityVerificationService;
import vn.yourhrm.people.internal.application.profile.IdentityVerificationService.VerificationView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Phase-2 profile of a person (Dev2 ppl-p2): emergency contacts (BR-PPL-018), certificates and practising licences
 * with the OSH flag (BR-PPL-019 full), VNeID verification (BR-PPL-012). Reads need {@code hr.employee.view}, writes
 * {@code hr.person.update}, in scope of one of the person's employments.
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class ProfileController {

    private final EmergencyContactService emergency;
    private final CertificateService certificates;
    private final IdentityVerificationService verification;

    ProfileController(EmergencyContactService emergency, CertificateService certificates,
            IdentityVerificationService verification) {
        this.emergency = emergency;
        this.certificates = certificates;
        this.verification = verification;
    }

    record EmergencyContactRequest(@NotBlank @Size(max = 200) String fullName, @Size(max = 32) String relationshipCode,
            @NotBlank @Size(max = 30) String phone, @Size(max = 30) String altPhone, @Size(max = 254) String email,
            @Size(max = 500) String addressText, @Min(1) @Max(9) Integer priority, UUID familyMemberId) {

        ContactData toData() {
            return new ContactData(fullName, relationshipCode, phone, altPhone, email, addressText, priority,
                    familyMemberId);
        }
    }

    record ChangeEmergencyContactRequest(@NotNull Integer version, @NotNull @Valid EmergencyContactRequest contact) {
    }

    record ConvertLegacyRequest(@NotNull UUID contactId, @NotNull @Valid EmergencyContactRequest contact) {
    }

    record CertificateRequest(@NotBlank @Size(max = 32) String certificateTypeCode, @NotBlank @Size(max = 300) String name,
            @Size(max = 300) String issuer, @Size(max = 64) String certificateNo, LocalDate issueDate,
            LocalDate expiryDate, Boolean safetyTraining) {

        CertificateData toData() {
            return new CertificateData(certificateTypeCode, name, issuer, certificateNo, issueDate, expiryDate,
                    Boolean.TRUE.equals(safetyTraining));
        }
    }

    record ChangeCertificateRequest(@NotNull Integer version, @NotNull @Valid CertificateRequest certificate) {
    }

    record VersionRequest(@NotNull Integer version) {
    }

    record AttachRequest(@NotNull UUID documentId) {
    }

    record VerifyRequest(@NotBlank String method, @NotBlank @Size(max = 20000) String capturedData, String context) {
    }

    // ---- emergency contacts (BR-PPL-018) ---------------------------------------------------------------------------

    @GetMapping("/persons/{personId}/emergency-contacts")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<ContactView> emergencyContacts(@PathVariable UUID personId) {
        return emergency.list(personId);
    }

    @PostMapping("/persons/{personId}/emergency-contacts")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public ContactView addEmergencyContact(@PathVariable UUID personId, @Valid @RequestBody EmergencyContactRequest r) {
        return emergency.add(personId, r.toData());
    }

    @PutMapping("/persons/{personId}/emergency-contacts/{contactId}")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public ContactView changeEmergencyContact(@PathVariable UUID personId, @PathVariable UUID contactId,
            @Valid @RequestBody ChangeEmergencyContactRequest r) {
        return emergency.change(personId, contactId, r.version(), r.contact().toData());
    }

    @DeleteMapping("/persons/{personId}/emergency-contacts/{contactId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public void removeEmergencyContact(@PathVariable UUID personId, @PathVariable UUID contactId) {
        emergency.remove(personId, contactId);
    }

    @GetMapping("/persons/{personId}/emergency-contacts/legacy-notes")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<LegacyNote> legacyNotes(@PathVariable UUID personId) {
        return emergency.legacyNotes(personId);
    }

    @PostMapping("/persons/{personId}/emergency-contacts/convert-legacy")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public ContactView convertLegacy(@PathVariable UUID personId, @Valid @RequestBody ConvertLegacyRequest r) {
        return emergency.convertLegacy(personId, r.contactId(), r.contact().toData());
    }

    @GetMapping("/emergency-contacts/missing")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<Missing> missingEmergencyContacts(@RequestParam(required = false) UUID legalEntityId) {
        return emergency.missing(legalEntityId);
    }

    // ---- certificates (BR-PPL-019) ---------------------------------------------------------------------------------

    @GetMapping("/persons/{personId}/certificates")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<CertificateView> certificates(@PathVariable UUID personId) {
        return certificates.list(personId);
    }

    @PostMapping("/persons/{personId}/certificates")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public CertificateView addCertificate(@PathVariable UUID personId, @Valid @RequestBody CertificateRequest r) {
        return certificates.add(personId, r.toData());
    }

    @PutMapping("/persons/{personId}/certificates/{certificateId}")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public CertificateView changeCertificate(@PathVariable UUID personId, @PathVariable UUID certificateId,
            @Valid @RequestBody ChangeCertificateRequest r) {
        return certificates.change(personId, certificateId, r.version(), r.certificate().toData());
    }

    @PostMapping("/persons/{personId}/certificates/{certificateId}/revoke")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public CertificateView revokeCertificate(@PathVariable UUID personId, @PathVariable UUID certificateId,
            @Valid @RequestBody VersionRequest r) {
        return certificates.revoke(personId, certificateId, r.version());
    }

    @DeleteMapping("/persons/{personId}/certificates/{certificateId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public void removeCertificate(@PathVariable UUID personId, @PathVariable UUID certificateId) {
        certificates.remove(personId, certificateId);
    }

    @PutMapping("/persons/{personId}/certificates/{certificateId}/scan")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public CertificateView attachCertificateScan(@PathVariable UUID personId, @PathVariable UUID certificateId,
            @Valid @RequestBody AttachRequest r) {
        return certificates.attachScan(personId, certificateId, r.documentId());
    }

    @GetMapping("/persons/{personId}/safety-training")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public SafetyStatus safetyTraining(@PathVariable UUID personId) {
        return certificates.safetyStatus(personId);
    }

    @GetMapping("/certificates/expiring")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<Expiring> expiringCertificates(@RequestParam(required = false) @Min(0) @Max(3660) Integer days) {
        return certificates.expiring(days);
    }

    @GetMapping("/certificates/safety-gaps")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<SafetyGap> safetyGaps(@RequestParam(required = false) UUID legalEntityId) {
        return certificates.safetyGaps(legalEntityId);
    }

    // ---- VNeID (BR-PPL-012) ----------------------------------------------------------------------------------------

    @GetMapping("/identity-verification/capabilities")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public Map<String, Object> verificationCapabilities() {
        return Map.of("vneidAvailable", verification.available(), "methods", List.of("VNEID_QR", "VNEID_NFC"));
    }

    @GetMapping("/persons/{personId}/identity-verifications")
    @RequiresPermission(PeoplePermissions.EMPLOYEE_VIEW)
    public List<VerificationView> verifications(@PathVariable UUID personId) {
        return verification.history(personId);
    }

    @PostMapping("/persons/{personId}/identity-verifications")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public VerificationView verify(@PathVariable UUID personId, @Valid @RequestBody VerifyRequest r) {
        return verification.verify(personId, r.method(), r.capturedData(), r.context());
    }
}
