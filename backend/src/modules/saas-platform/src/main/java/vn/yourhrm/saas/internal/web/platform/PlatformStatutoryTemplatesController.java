package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_APPROVER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;

import java.util.List;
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
import vn.yourhrm.saas.internal.application.platform.StatutoryTemplateAuthoringService;
import vn.yourhrm.saas.internal.application.platform.StatutoryTemplateAuthoringService.Draft;
import vn.yourhrm.saas.internal.application.platform.StatutoryTemplateAuthoringService.PublishResult;
import vn.yourhrm.saas.internal.infra.reporting.TemplateRows.TemplateRow;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Statutory template authoring and publication, operator back-office (BR-SAAS-052, US-SAAS-050): draft (author),
 * approve (another operator), publish or withdraw (publisher), without an application release.
 */
@RestController
@RequestMapping("/api/v1/platform/statutory-templates")
class PlatformStatutoryTemplatesController {

    private final StatutoryTemplateAuthoringService templates;

    PlatformStatutoryTemplatesController(StatutoryTemplateAuthoringService templates) {
        this.templates = templates;
    }

    @GetMapping
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER})
    public List<TemplateRow> list(@RequestParam(name = "formCode", required = false) String formCode) {
        return OperatorCall.call(() -> templates.list(formCode));
    }

    @GetMapping("/{id}")
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER})
    public TemplateRow get(@PathVariable UUID id) {
        return OperatorCall.call(() -> templates.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public TemplateRow create(@RequestBody Draft body) {
        return OperatorCall.call(() -> templates.create(body));
    }

    @PutMapping("/{id}")
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public TemplateRow update(@PathVariable UUID id, @RequestBody Draft body) {
        return OperatorCall.call(() -> templates.update(id, body));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public void delete(@PathVariable UUID id) {
        OperatorCall.call(() -> {
            templates.delete(id);
            return null;
        });
    }

    @PostMapping("/{id}/approve")
    @RequiresPlatformRole(LEGAL_APPROVER)
    public TemplateRow approve(@PathVariable UUID id) {
        return OperatorCall.call(() -> templates.approve(id));
    }

    @PostMapping("/{id}/return-to-draft")
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER})
    public TemplateRow returnToDraft(@PathVariable UUID id) {
        return OperatorCall.call(() -> templates.returnToDraft(id));
    }

    @PostMapping("/{id}/publish")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public PublishResult publish(@PathVariable UUID id) {
        return OperatorCall.call(() -> templates.publish(id));
    }

    @PostMapping("/{id}/withdraw")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public TemplateRow withdraw(@PathVariable UUID id) {
        return OperatorCall.call(() -> templates.withdraw(id));
    }
}
