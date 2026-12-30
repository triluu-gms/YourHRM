package vn.yourhrm.people.internal.web.profile;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService;
import vn.yourhrm.people.internal.application.profile.EmergencyContactService.ContactView;
import vn.yourhrm.people.internal.application.profile.PersonalChangeRequestService;
import vn.yourhrm.people.internal.application.profile.PersonalChangeRequestService.RequestView;
import vn.yourhrm.people.internal.application.profile.PersonalChangeRequestService.SubmitRequest;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Personal-data change requests (BR-PPL-022, Dev2 ppl-p2): the employee's own requests in ESS ({@code /me}, SELF scope
 * of {@code hr.ess.request} / {@code hr.ess.view}), and HR's list / entry on behalf (scope of {@code hr.person.update}).
 * Approvals happen in Core's inbox ({@code hr.PERSONAL_DATA_CHANGE}).
 */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class PersonalChangeRequestController {

    private final PersonalChangeRequestService requests;
    private final EmergencyContactService emergency;
    private final SelfServiceScope self;

    PersonalChangeRequestController(PersonalChangeRequestService requests, EmergencyContactService emergency,
            SelfServiceScope self) {
        this.requests = requests;
        this.emergency = emergency;
        this.self = self;
    }

    record ChangeRequest(@NotBlank String requestType, LocalDate effectiveDate, @NotNull Map<String, Object> values,
            UUID evidenceDocumentId, @Size(max = 2000) String note) {

        SubmitRequest toSubmit() {
            return new SubmitRequest(requestType, effectiveDate, values, evidenceDocumentId, note);
        }
    }

    // ---- ESS -------------------------------------------------------------------------------------------------------

    @GetMapping("/me/change-requests")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<RequestView> mine() {
        return requests.mine();
    }

    @PostMapping("/me/change-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public RequestView submit(@Valid @RequestBody ChangeRequest r) {
        return requests.submit(r.toSubmit());
    }

    @PostMapping(path = "/me/change-requests/evidence", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public Documents.DocumentView uploadEvidence(@RequestPart("file") MultipartFile file) throws IOException {
        return requests.uploadEvidence(file.getOriginalFilename(), file.getContentType(), file.getBytes());
    }

    @PostMapping("/me/change-requests/{id}/cancel")
    @RequiresPermission(PeoplePermissions.ESS_REQUEST)
    public RequestView cancel(@PathVariable UUID id) {
        return requests.cancelMine(id);
    }

    /** The caller's emergency contacts (BR-PPL-018 in ESS; changes go through change requests). */
    @GetMapping("/me/emergency-contacts")
    @RequiresPermission(PeoplePermissions.ESS_VIEW)
    public List<ContactView> myEmergencyContacts() {
        return emergency.rows(self.require(PeoplePermissions.ESS_VIEW).personId());
    }

    // ---- HR --------------------------------------------------------------------------------------------------------

    @GetMapping("/personal-change-requests")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public List<RequestView> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID personId) {
        return requests.list(status, personId);
    }

    @PostMapping("/persons/{personId}/change-requests")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public RequestView submitOnBehalf(@PathVariable UUID personId, @Valid @RequestBody ChangeRequest r) {
        return requests.submitOnBehalf(personId, r.toSubmit());
    }

    @GetMapping("/personal-change-requests/{id}/evidence-link")
    @RequiresPermission(PeoplePermissions.PERSON_UPDATE)
    public Documents.DownloadLink evidenceLink(@PathVariable UUID id) {
        return requests.evidenceLink(id);
    }
}
