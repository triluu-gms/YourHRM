package vn.yourhrm.saas.internal.web.privacy;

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
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.privacy.ConsentService;
import vn.yourhrm.saas.internal.application.privacy.ConsentService.SubjectConsent;
import vn.yourhrm.saas.internal.application.privacy.DsrService;
import vn.yourhrm.saas.internal.application.privacy.DsrService.ExportLink;
import vn.yourhrm.saas.internal.application.privacy.DsrService.DsrView;
import vn.yourhrm.saas.internal.application.privacy.DsrService.SelfRequest;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ConsentRow;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.common.privacy.ConsentChecks;

/**
 * The employee's privacy page in ESS (US-SAAS-041/042): the notices in effect and the consent state per purpose,
 * give or withdraw consent any time (channel ESS, with the notice version shown), and data subject requests about
 * oneself. The subject is always the signed-in user's own person (SELF scope), never a request parameter.
 */
@RestController
@RequestMapping("/api/v1/saas/me/privacy")
class EssPrivacyController {

    record GiveRequest(Integer noticeVersion) {
    }

    private final ConsentService consents;
    private final DsrService dsr;

    EssPrivacyController(ConsentService consents, DsrService dsr) {
        this.consents = consents;
        this.dsr = dsr;
    }

    @GetMapping("/consents")
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public List<SubjectConsent> consents() {
        return consents.ofSubject(ConsentChecks.PERSON, dsr.selfPerson());
    }

    @PostMapping("/consents/{purpose}")
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public ConsentRow give(@PathVariable String purpose, @RequestBody GiveRequest body) {
        return consents.give(ConsentChecks.PERSON, dsr.selfPerson(), purpose, body == null ? null : body.noticeVersion(),
                "ESS");
    }

    @PostMapping("/consents/{purpose}/withdraw")
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public ConsentRow withdraw(@PathVariable String purpose) {
        return consents.withdraw(ConsentChecks.PERSON, dsr.selfPerson(), purpose, "ESS");
    }

    @GetMapping("/requests")
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public List<DsrView> requests() {
        return dsr.ofSubject(dsr.selfPerson());
    }

    /** My own export archive, once the DPO completed the request: a short-lived signed link. */
    @GetMapping("/requests/{id}/export")
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public ExportLink export(@PathVariable UUID id) {
        return dsr.exportLinkForSelf(id);
    }

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.PRIVACY_SELF)
    public DsrView open(@RequestBody SelfRequest body) {
        UUID me = dsr.selfPerson();
        return dsr.openSelf(me, body);
    }
}
