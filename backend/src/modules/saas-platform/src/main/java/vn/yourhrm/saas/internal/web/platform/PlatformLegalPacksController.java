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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService.CreatePack;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService.NewDefinition;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService.NewValue;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService.PackView;
import vn.yourhrm.saas.internal.application.platform.PackAuthoringService.PublishResult;
import vn.yourhrm.saas.internal.domain.legal.ParamDefinition;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/** Legal pack authoring and publication, operator back-office (P10, US-SAAS-030/031/032). */
@RestController
@RequestMapping("/api/v1/platform/legal-packs")
class PlatformLegalPacksController {

    record TestRun(String testSuiteRef) {
    }

    private final PackAuthoringService packs;

    PlatformLegalPacksController(PackAuthoringService packs) {
        this.packs = packs;
    }

    @GetMapping
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER})
    public List<PackView> list() {
        return OperatorCall.call(packs::list);
    }

    @GetMapping("/definitions")
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER})
    public List<ParamDefinition> definitions() {
        return OperatorCall.call(packs::definitions);
    }

    @PostMapping("/definitions")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public ParamDefinition define(@RequestBody NewDefinition body) {
        return OperatorCall.call(() -> packs.define(body));
    }

    @GetMapping("/{id}")
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER, LEGAL_PUBLISHER})
    public PackView get(@PathVariable UUID id) {
        return OperatorCall.call(() -> packs.get(id));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public PackView create(@RequestBody CreatePack body) {
        return OperatorCall.call(() -> packs.create(body));
    }

    @PostMapping("/{id}/values")
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public PackView addValue(@PathVariable UUID id, @RequestBody NewValue body) {
        return OperatorCall.call(() -> packs.addValue(id, body));
    }

    @DeleteMapping("/{id}/values/{valueId}")
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public PackView deleteValue(@PathVariable UUID id, @PathVariable UUID valueId) {
        return OperatorCall.call(() -> packs.deleteValue(id, valueId));
    }

    @PostMapping("/{id}/submit-test")
    @RequiresPlatformRole(LEGAL_AUTHOR)
    public PackView submitForTest(@PathVariable UUID id, @RequestBody TestRun body) {
        return OperatorCall.call(() -> packs.submitForTest(id, body == null ? null : body.testSuiteRef()));
    }

    @PostMapping("/{id}/return-to-draft")
    @RequiresPlatformRole({LEGAL_AUTHOR, LEGAL_APPROVER})
    public PackView returnToDraft(@PathVariable UUID id) {
        return OperatorCall.call(() -> packs.returnToDraft(id));
    }

    @PostMapping("/{id}/approve")
    @RequiresPlatformRole(LEGAL_APPROVER)
    public PackView approve(@PathVariable UUID id) {
        return OperatorCall.call(() -> packs.approve(id));
    }

    @PostMapping("/{id}/publish")
    @RequiresPlatformRole(LEGAL_PUBLISHER)
    public PublishResult publish(@PathVariable UUID id) {
        return OperatorCall.call(() -> packs.publish(id));
    }
}
