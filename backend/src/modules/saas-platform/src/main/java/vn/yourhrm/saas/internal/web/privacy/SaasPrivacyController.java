package vn.yourhrm.saas.internal.web.privacy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.privacy.ConsentService;
import vn.yourhrm.saas.internal.application.privacy.ConsentService.DefinePurpose;
import vn.yourhrm.saas.internal.application.privacy.ConsentService.NoticeRequest;
import vn.yourhrm.saas.internal.application.privacy.ConsentService.Purpose;
import vn.yourhrm.saas.internal.application.privacy.ConsentService.SubjectConsent;
import vn.yourhrm.saas.internal.application.privacy.DpiaService;
import vn.yourhrm.saas.internal.application.privacy.DpiaService.Dpia;
import vn.yourhrm.saas.internal.application.privacy.DsrService;
import vn.yourhrm.saas.internal.application.privacy.DsrService.Completion;
import vn.yourhrm.saas.internal.application.privacy.DsrService.Decision;
import vn.yourhrm.saas.internal.application.privacy.DsrService.DsrView;
import vn.yourhrm.saas.internal.application.privacy.DsrService.ExportLink;
import vn.yourhrm.saas.internal.application.privacy.DsrService.OpenRequest;
import vn.yourhrm.saas.internal.application.privacy.DsrService.Verification;
import vn.yourhrm.saas.internal.application.privacy.PersonalDataInventoryService;
import vn.yourhrm.saas.internal.application.privacy.PersonalDataInventoryService.Inventory;
import vn.yourhrm.saas.internal.application.privacy.TenantIncidents;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.ConsentRow;
import vn.yourhrm.saas.internal.infra.privacy.ConsentStore.NoticeRow;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore.PolicyRow;
import vn.yourhrm.saas.internal.infra.privacy.TenantIncidentStore.TenantIncident;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * The tenant DPO's privacy registers (EP-SAAS-06): personal-data inventory and Excel export (US-SAAS-038), retention
 * register (039, read-only), consent purposes and versioned notices (040), the consent register and paper consents
 * (041), data subject requests (042/043), the DPIA template (044) and the security incidents the tenant was notified
 * of (045).
 */
@RestController
@RequestMapping("/api/v1/saas/privacy")
class SaasPrivacyController {

    record ConsentRequest(String subjectType, UUID subjectId, String purposeCode, Integer noticeVersion,
            String channel) {
    }

    record PublishRequest(Integer version) {
    }

    private final PersonalDataInventoryService inventory;
    private final ConsentService consents;
    private final DsrService dsr;
    private final DpiaService dpia;
    private final TenantIncidents incidents;

    SaasPrivacyController(PersonalDataInventoryService inventory, ConsentService consents, DsrService dsr,
            DpiaService dpia, TenantIncidents incidents) {
        this.inventory = inventory;
        this.consents = consents;
        this.dsr = dsr;
        this.dpia = dpia;
        this.incidents = incidents;
    }

    // ------------------------------------------------------------------------------------ inventory / retention

    @GetMapping("/inventory")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public Inventory inventory() {
        return inventory.inventory();
    }

    @GetMapping("/inventory/export")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public ResponseEntity<byte[]> inventoryExcel() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"personal-data-inventory.xlsx\"")
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(inventory.excel());
    }

    @GetMapping("/retention-policies")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<PolicyRow> retention() {
        return inventory.retentionPolicies();
    }

    @GetMapping("/dpia")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public Dpia dpia() {
        return dpia.template();
    }

    @GetMapping("/dpia/html")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public ResponseEntity<byte[]> dpiaHtml() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"dpia.html\"")
                .contentType(new MediaType("text", "html", StandardCharsets.UTF_8))
                .body(dpia.html().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/incidents")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<TenantIncident> incidents() {
        return incidents.list();
    }

    // ------------------------------------------------------------------------------------- purposes / notices

    @GetMapping("/consent-purposes")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<Purpose> purposes() {
        return consents.purposes();
    }

    @PostMapping("/consent-purposes")
    @RequiresPermission(SaasPermissions.CONSENT_NOTICE_UPDATE)
    public Purpose definePurpose(@RequestBody DefinePurpose body) {
        return consents.definePurpose(body);
    }

    @GetMapping("/consent-notices")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<NoticeRow> notices(@RequestParam(required = false) String purpose) {
        return consents.notices(purpose);
    }

    @PostMapping("/consent-purposes/{purpose}/notices")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.CONSENT_NOTICE_UPDATE)
    public NoticeRow createNotice(@PathVariable String purpose, @RequestBody NoticeRequest body) {
        return consents.createNotice(purpose, body);
    }

    @PutMapping("/consent-notices/{id}")
    @RequiresPermission(SaasPermissions.CONSENT_NOTICE_UPDATE)
    public NoticeRow updateNotice(@PathVariable UUID id, @RequestBody NoticeRequest body) {
        return consents.updateNotice(id, body);
    }

    @PostMapping("/consent-notices/{id}/publish")
    @RequiresPermission(SaasPermissions.CONSENT_NOTICE_UPDATE)
    public NoticeRow publish(@PathVariable UUID id, @RequestBody(required = false) PublishRequest body) {
        return consents.publishNotice(id, body == null ? null : body.version());
    }

    // --------------------------------------------------------------------------------------- consent register

    @GetMapping("/consents")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<ConsentRow> register(@RequestParam(required = false) String purpose,
            @RequestParam(required = false) String status, @RequestParam(required = false) Integer limit) {
        return consents.register(purpose, status, limit);
    }

    @GetMapping("/consents/subjects/{subjectType}/{subjectId}")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<SubjectConsent> subject(@PathVariable String subjectType, @PathVariable UUID subjectId) {
        return consents.ofSubject(subjectType, subjectId);
    }

    @GetMapping("/consents/subjects/{subjectType}/{subjectId}/history")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<ConsentRow> history(@PathVariable String subjectType, @PathVariable UUID subjectId) {
        return consents.history(subjectType, subjectId);
    }

    /** The DPO records a consent given on paper (channel PAPER, default) or in person (DPO). */
    @PostMapping("/consents")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public ConsentRow recordConsent(@RequestBody ConsentRequest body) {
        dsr.requireSubject(body.subjectType(), body.subjectId());
        return consents.give(body.subjectType(), body.subjectId(), body.purposeCode(), body.noticeVersion(),
                body.channel() == null ? "PAPER" : body.channel());
    }

    @PostMapping("/consents/withdraw")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public ConsentRow withdrawConsent(@RequestBody ConsentRequest body) {
        return consents.withdraw(body.subjectType(), body.subjectId(), body.purposeCode(),
                body.channel() == null ? "PAPER" : body.channel());
    }

    // ---------------------------------------------------------------------------------------------------- DSR

    @GetMapping("/dsr")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public List<DsrView> requests(@RequestParam(required = false) String status,
            @RequestParam(required = false) UUID subjectId, @RequestParam(required = false) Integer limit) {
        return dsr.list(status, subjectId, limit);
    }

    @GetMapping("/dsr/{id}")
    @RequiresPermission(SaasPermissions.PRIVACY_VIEW)
    public DsrView request(@PathVariable UUID id) {
        return dsr.get(id);
    }

    @PostMapping("/dsr")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView open(@RequestBody OpenRequest body) {
        return dsr.open(body);
    }

    @PostMapping("/dsr/{id}/verify")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView verify(@PathVariable UUID id, @RequestBody Verification body) {
        return dsr.verify(id, body);
    }

    @PostMapping("/dsr/{id}/approve")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView approve(@PathVariable UUID id, @RequestBody(required = false) Decision body) {
        return dsr.approve(id, body);
    }

    @PostMapping("/dsr/{id}/reject")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView reject(@PathVariable UUID id, @RequestBody Decision body) {
        return dsr.reject(id, body);
    }

    @PostMapping("/dsr/{id}/complete")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView complete(@PathVariable UUID id, @RequestBody Completion body) {
        return dsr.complete(id, body);
    }

    /** Runs the failed modules of an approved request again (US-SAAS-043). */
    @PostMapping("/dsr/{id}/retry")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public DsrView retry(@PathVariable UUID id) {
        return dsr.retryFailed(id);
    }

    /** A short-lived signed link to the export archive (every module's part plus a manifest). */
    @GetMapping("/dsr/{id}/export")
    @RequiresPermission(SaasPermissions.DSR_MANAGE)
    public ExportLink export(@PathVariable UUID id) {
        return dsr.exportLink(id);
    }
}
