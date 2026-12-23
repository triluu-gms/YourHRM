package vn.yourhrm.core.internal.web;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.internal.application.ESignService;
import vn.yourhrm.core.internal.application.ESignService.RequestView;
import vn.yourhrm.core.internal.application.ESignService.SignerInput;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * E-signature of documents (BR-CORE-103). Access follows the document: sending and cancelling need the type's manage
 * permission on the owner record, reading needs its view permission (checked by the document service).
 */
@RestController
@RequestMapping("/api/v1/core")
class ESignController {

    private static final String BY_DOCUMENT = "Access follows the document's owner record (document service check)";

    record SendBody(List<SignerInput> signers, String message) {
    }

    record CancelBody(String reason) {
    }

    private final ESignService esign;

    ESignController(ESignService esign) {
        this.esign = esign;
    }

    @PostMapping("/documents/{id}/esign")
    @ResponseStatus(HttpStatus.CREATED)
    @PublicEndpoint(reason = BY_DOCUMENT)
    public RequestView send(@PathVariable UUID id, @RequestBody SendBody body) {
        return esign.send(id, body.signers(), body.message());
    }

    @GetMapping("/documents/{id}/esign-requests")
    @PublicEndpoint(reason = BY_DOCUMENT)
    public List<RequestView> forDocument(@PathVariable UUID id) {
        return esign.forDocument(id);
    }

    @GetMapping("/esign-requests/{id}")
    @PublicEndpoint(reason = BY_DOCUMENT)
    public RequestView get(@PathVariable UUID id) {
        return esign.view(id);
    }

    @PostMapping("/esign-requests/{id}/refresh")
    @PublicEndpoint(reason = BY_DOCUMENT)
    public RequestView refresh(@PathVariable UUID id) {
        return esign.refresh(id);
    }

    @PostMapping("/esign-requests/{id}/cancel")
    @PublicEndpoint(reason = BY_DOCUMENT)
    public RequestView cancel(@PathVariable UUID id, @RequestBody(required = false) CancelBody body) {
        return esign.cancel(id, body == null ? null : body.reason());
    }
}
