package vn.yourhrm.saas.internal.web.ops;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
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
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.application.mail.SaasMailService.SenderView;
import vn.yourhrm.saas.internal.application.ops.ReleaseNoticeService;
import vn.yourhrm.saas.internal.application.ops.TenantJobService;
import vn.yourhrm.saas.internal.application.ops.TenantJobService.JobList;
import vn.yourhrm.saas.internal.application.ops.TenantJobService.JobView;
import vn.yourhrm.saas.internal.application.support.SupportTicketService;
import vn.yourhrm.saas.internal.application.support.SupportTicketService.TicketView;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService.TenantToggles;
import vn.yourhrm.saas.internal.infra.ops.ReleaseNoticeStore.Notice;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Platform operations as a tenant sees them (EP-SAAS-10, US-SAAS-058): its job monitor, calculation toggles,
 * release / maintenance notices, support tickets and the sender identity of its system e-mail.
 */
@RestController
@RequestMapping("/api/v1/saas")
class TenantOperationsController {

    record OptIn(boolean optIn) {
    }

    record SenderRequest(String displayName, String replyTo) {
    }

    private final TenantJobService jobs;
    private final FeatureToggleService toggles;
    private final ReleaseNoticeService notices;
    private final SupportTicketService support;
    private final SaasMailService mail;

    TenantOperationsController(TenantJobService jobs, FeatureToggleService toggles, ReleaseNoticeService notices,
            SupportTicketService support, SaasMailService mail) {
        this.jobs = jobs;
        this.toggles = toggles;
        this.notices = notices;
        this.support = support;
        this.mail = mail;
    }

    // ---------------------------------------------------------------- jobs (US-SAAS-071)

    @GetMapping("/jobs")
    @RequiresPermission(SaasPermissions.JOB_VIEW)
    public JobList jobs(@RequestParam(required = false) String queue, @RequestParam(required = false) String state,
            @RequestParam(required = false) String jobType, @RequestParam(required = false) Integer limit) {
        return jobs.list(queue, state, jobType, limit);
    }

    @PostMapping("/jobs/{id}/retry")
    @RequiresPermission(SaasPermissions.JOB_UPDATE)
    public JobView retry(@PathVariable UUID id) {
        return jobs.retry(id);
    }

    @PostMapping("/jobs/{id}/cancel")
    @RequiresPermission(SaasPermissions.JOB_UPDATE)
    public JobView cancel(@PathVariable UUID id) {
        return jobs.cancel(id);
    }

    // ---------------------------------------------------------------- toggles (US-SAAS-072)

    @GetMapping("/me/toggles")
    @PublicEndpoint(reason = "Every tenant user may see which calculation toggles affect their own tenant")
    public TenantToggles myToggles() {
        return toggles.mine();
    }

    @PutMapping("/me/toggles/{key}")
    @RequiresPermission(SaasPermissions.FEATURE_TOGGLE_UPDATE)
    public TenantToggles choose(@PathVariable String key, @RequestBody OptIn body) {
        return toggles.choose(key, body.optIn());
    }

    // ---------------------------------------------------------------- notices (US-SAAS-073)

    @GetMapping("/notices")
    @PublicEndpoint(reason = "Maintenance banners and release notes are shown to every tenant user")
    public List<Notice> notices() {
        return notices.current();
    }

    @GetMapping("/notices/acknowledged")
    @PublicEndpoint(reason = "Every tenant user sees which notices they dismissed (US-SAAS-073)")
    public List<UUID> acknowledgedNotices() {
        return notices.acknowledgedByMe();
    }

    @PostMapping("/notices/{id}/acknowledge")
    @PublicEndpoint(reason = "Every tenant user may dismiss a notice banner for themselves (US-SAAS-073)")
    public List<UUID> acknowledgeNotice(@PathVariable UUID id) {
        return notices.acknowledge(id);
    }

    // ---------------------------------------------------------------- support tickets (US-SAAS-074)

    @GetMapping("/support-tickets")
    @RequiresPermission(SaasPermissions.SUPPORT_TICKET_VIEW)
    public List<TicketView> tickets(@RequestParam(defaultValue = "false") boolean openOnly) {
        return support.mine(openOnly);
    }

    @PostMapping("/support-tickets")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.SUPPORT_TICKET_CREATE)
    public TicketView open(@RequestBody SupportTicketService.NewTicket body) {
        return support.open(body);
    }

    @GetMapping("/support-tickets/{id}")
    @RequiresPermission(SaasPermissions.SUPPORT_TICKET_VIEW)
    public TicketView ticket(@PathVariable UUID id) {
        return support.get(id);
    }

    @PostMapping("/support-tickets/{id}/comments")
    @RequiresPermission(SaasPermissions.SUPPORT_TICKET_CREATE)
    public TicketView comment(@PathVariable UUID id, @RequestBody SupportTicketService.Comment body) {
        return support.comment(id, body);
    }

    // ---------------------------------------------------------------- e-mail sender (US-SAAS-058)

    @GetMapping("/mail-settings")
    @RequiresPermission(SaasPermissions.MAIL_SETTINGS_VIEW)
    public SenderView sender() {
        return mail.sender();
    }

    @PutMapping("/mail-settings")
    @RequiresPermission(SaasPermissions.MAIL_SETTINGS_UPDATE)
    public SenderView saveSender(@RequestBody SenderRequest body) {
        return mail.saveSender(body.displayName(), body.replyTo());
    }

}
