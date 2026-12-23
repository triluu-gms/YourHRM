package vn.yourhrm.people.internal.web.documents;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.documents.EContractService;
import vn.yourhrm.people.internal.application.documents.EContractService.EnvelopeView;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** E-signature of contracts, appendices (BR-PPL-058), decisions and letters (BR-PPL-134), Dev2 ppl-p2. */
@Entitled("module.hr")
@RestController
@RequestMapping("/api/v1/people")
class EContractController {

    private final EContractService esign;

    EContractController(EContractService esign) {
        this.esign = esign;
    }

    record SendBody(@Size(max = 200) String employerSignerName, @Email @Size(max = 254) String employerSignerEmail,
            @Email @Size(max = 254) String employeeEmail, @Size(max = 1000) String message) {
    }

    @GetMapping("/esign/capabilities")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public Map<String, Object> capabilities() {
        return Map.of("available", esign.available());
    }

    /** {@code subjectType}: contracts, appendices, decisions, letters. */
    @PostMapping("/{subjectType}/{id}/esign")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public EnvelopeView send(@PathVariable String subjectType, @PathVariable UUID id,
            @RequestBody(required = false) SendBody r) {
        SendBody b = r == null ? new SendBody(null, null, null, null) : r;
        String type = switch (subjectType) {
            case "contracts" -> "CONTRACT";
            case "contract-appendices" -> "APPENDIX";
            case "decisions" -> "DECISION";
            case "letters" -> "LETTER";
            default -> subjectType;
        };
        return esign.send(type, id, new EContractService.SendRequest(b.employerSignerName(),
                b.employerSignerEmail(), b.employeeEmail(), b.message()));
    }

    @GetMapping("/esign/envelopes/{id}")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public EnvelopeView get(@PathVariable UUID id) {
        return esign.get(id);
    }

    @PostMapping("/esign/envelopes/{id}/refresh")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public EnvelopeView refresh(@PathVariable UUID id) {
        return esign.refresh(id);
    }

    @PostMapping("/esign/envelopes/{id}/cancel")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public EnvelopeView cancel(@PathVariable UUID id) {
        return esign.cancel(id);
    }

    @PostMapping("/esign/envelopes/{id}/national-registration")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public EnvelopeView retryNational(@PathVariable UUID id) {
        return esign.retryNational(id);
    }

    @GetMapping("/persons/{personId}/esign/envelopes")
    @RequiresPermission(PeoplePermissions.ESIGN_SEND)
    public List<EnvelopeView> ofPerson(@PathVariable UUID personId) {
        return esign.ofPerson(personId);
    }
}
