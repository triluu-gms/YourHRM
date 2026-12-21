package vn.yourhrm.saas.api;

/**
 * Permission codes owned by SaaS Platform (registered through the SaaS {@code PermissionCatalogue}; owner module
 * {@code saas}, so every code starts with {@code saas.}). Operator back-office access is not a tenant permission and
 * is not listed here.
 */
public final class SaasPermissions {

    private SaasPermissions() {
    }

    /**
     * The published legal parameter packs, the values in effect for a date and scope (pack and tenant overrides) and
     * the tenant's override sets (BR-SAAS-032, US-SAAS-034, US-SAAS-037).
     */
    public static final String LEGAL_PARAM_VIEW = "saas.legal_param.view";

    /**
     * Draft a set of tenant overrides of the parameters the law lets a company improve on, and submit it for approval
     * through the Core workflow {@code saas.LEGAL_PARAM_OVERRIDE} (BR-SAAS-032, US-SAAS-034).
     */
    public static final String LEGAL_PARAM_OVERRIDE = "saas.legal_param_override.update";

    /** Change the tenant's language, time zone, formats, currency, fiscal year and week start (BR-SAAS-025). */
    public static final String TENANT_SETTINGS_UPDATE = "saas.tenant_settings.update";

    /**
     * The platform support grants of the tenant: requested, approved, active, ended (BR-SAAS-033, US-SAAS-016).
     * Privileged: never granted inside a support session.
     */
    public static final String SUPPORT_GRANT_VIEW = "saas.support_grant.view";

    /** Revoke an approved or active support grant before it expires (US-SAAS-016). Privileged. */
    public static final String SUPPORT_GRANT_REVOKE = "saas.support_grant.update";

    /** The log of every operator access to the tenant (BR-SAAS-037, US-SAAS-019, R3-08 minimal). Privileged. */
    public static final String OPERATOR_ACCESS_LOG_VIEW = "saas.operator_access_log.view";

    /** Export the operator access log to Excel (US-SAAS-019). Privileged. */
    public static final String OPERATOR_ACCESS_LOG_EXPORT = "saas.operator_access_log.export";

    /** The tenant's password, MFA, session and activation policy and its push status (BR-SAAS-038/039/043). */
    public static final String IDENTITY_POLICY_VIEW = "saas.identity_policy.view";

    /** Change the tenant's identity policy; pushed to Keycloak, row-audited (US-SAAS-022/024/025). */
    public static final String IDENTITY_POLICY_UPDATE = "saas.identity_policy.update";

    /** Force a user or the whole tenant out of every session (US-SAAS-025). */
    public static final String USER_SESSION_REVOKE = "saas.user_session.delete";

    /** Reset a user's MFA enrolment and re-apply MFA-by-role (US-SAAS-023/024); needs step-up. */
    public static final String USER_MFA_RESET = "saas.user_mfa.update";

    /** See ESS activations and the "no e-mail, printed payslip" list (US-SAAS-028). */
    public static final String ESS_ACTIVATION_VIEW = "saas.ess_activation.view";

    /** Send or resend ESS activation e-mails in bulk (US-SAAS-028; never without an e-mail, R3-05). */
    public static final String ESS_ACTIVATION_EXECUTE = "saas.ess_activation.execute";

    /** The security and login activity report (US-SAAS-029). */
    public static final String SECURITY_REPORT_VIEW = "saas.security_report.view";

    /** Export the security and login activity report as CSV (US-SAAS-029). */
    public static final String SECURITY_REPORT_EXPORT = "saas.security_report.export";

    /**
     * The privacy registers of the tenant (BR-SAAS-079..084): personal-data inventory and its Excel export, retention
     * register, DPIA template, consent purposes / notices / register, data subject requests and the security incidents
     * the tenant was notified of.
     */
    public static final String PRIVACY_VIEW = "saas.privacy.view";

    /** Define consent purposes and draft / publish versioned consent notices (BR-SAAS-080, US-SAAS-040). */
    public static final String CONSENT_NOTICE_UPDATE = "saas.consent_notice.update";

    /**
     * Run data subject requests as DPO (BR-SAAS-081, US-SAAS-042/043): log, verify identity, approve or reject (which
     * fans the request out to every module), record a consent on paper, download the export archive and complete with
     * evidence. Privileged: the export holds the subject's decrypted identifiers.
     */
    public static final String DSR_MANAGE = "saas.dsr.execute";

    /**
     * The employee's own privacy page in ESS (SELF scope, US-SAAS-041): read the notices, give and withdraw consent,
     * and file a data subject request about oneself.
     */
    public static final String PRIVACY_SELF = "saas.privacy_self.update";

    /**
     * The report catalogue: see and preview the reports of the modules (BR-SAAS-046, US-SAAS-046); each report also
     * needs its own permission, whose data scope and masking apply.
     */
    public static final String REPORT_VIEW = "saas.report.view";

    /** Download a report or a list screen as xlsx / PDF / CSV (US-SAAS-047..049); audited. */
    public static final String REPORT_EXPORT = "saas.report.export";

    /** The output file centre: list and download bank, GL and tax files (US-SAAS-052); each kind needs its own. */
    public static final String OUTPUT_FILE_VIEW = "saas.output_file.view";

    /** Mark an output file uploaded to the bank / eTax / the accounting system (US-SAAS-052). */
    public static final String OUTPUT_FILE_UPDATE = "saas.output_file.update";

    /** The published statutory templates and XML validation against their XSD (US-SAAS-050 / 051). */
    public static final String STATUTORY_TEMPLATE_VIEW = "saas.statutory_template.view";

    /**
     * The go-live onboarding of the tenant (EP-SAAS-09): template catalogue, cut-over plans, onboarding dashboard,
     * reconciliation report, adjustment batches and payroll comparison (US-SAAS-059..070).
     */
    public static final String GOLIVE_VIEW = "saas.golive.view";

    /**
     * Maintain the cut-over plans, the customer control totals, the explanations of differences, the reconciliation
     * runs, draft adjustment batches and comparison notes (US-SAAS-060/064/065/068/070).
     */
    public static final String GOLIVE_UPDATE = "saas.golive.update";

    /** Sign the go-live reconciliation as the customer's HR/C&amp;B or finance lead (BR-SAAS-072, US-SAAS-066). */
    public static final String GOLIVE_SIGNOFF = "saas.golive_signoff.approve";

    /** Approve or reject an opening-balance adjustment batch after the lock (BR-SAAS-088, US-SAAS-068). */
    public static final String GOLIVE_ADJUSTMENT_APPROVE = "saas.golive_adjustment.approve";

    /** Release notes and maintenance notices of the vendor, and their notifications (US-SAAS-073). */
    public static final String RELEASE_NOTICE_VIEW = "saas.release_notice.view";

    /** The tenant's own background jobs: type, state, progress, errors (US-SAAS-071). */
    public static final String JOB_VIEW = "saas.job.view";

    /** Retry or cancel the tenant's jobs where the job type allows it (US-SAAS-071). */
    public static final String JOB_UPDATE = "saas.job.update";

    /** Opt the tenant in early to a calculation toggle that allows it (US-SAAS-072). */
    public static final String FEATURE_TOGGLE_UPDATE = "saas.feature_toggle.update";

    /** The tenant's support tickets and their SLA clock (US-SAAS-074). */
    public static final String SUPPORT_TICKET_VIEW = "saas.support_ticket.view";

    /** Open a support ticket or add to it (US-SAAS-074). */
    public static final String SUPPORT_TICKET_CREATE = "saas.support_ticket.create";

    /** The sender identity of the tenant's system e-mail (US-SAAS-058). */
    public static final String MAIL_SETTINGS_VIEW = "saas.mail_settings.view";

    /** Change the sender name / Reply-To of the tenant's system e-mail (US-SAAS-058). */
    public static final String MAIL_SETTINGS_UPDATE = "saas.mail_settings.update";

    /**
     * The tenant's subscription, plan, metered usage, invoices and payments (BR-SAAS-006/011/013/014/016, Phase 2).
     */
    public static final String BILLING_VIEW = "saas.billing.view";

    /**
     * Change plan or billing cycle (prorated, BR-SAAS-011), apply a promotion code (010), pay an invoice online (016).
     * Privileged.
     */
    public static final String BILLING_UPDATE = "saas.billing.update";

    /**
     * Start, accept or cancel a transfer of the tenant's ownership (BR-SAAS-020); only the current Tenant Owner starts
     * one, only the named new owner accepts it. Privileged.
     */
    public static final String OWNERSHIP_TRANSFER = "saas.tenant_ownership.update";

    /**
     * Offboarding of the tenant (P8): the full exports and their status, the retention date, legal holds and the purge
     * certificate (BR-SAAS-018/019).
     */
    public static final String OFFBOARDING_VIEW = "saas.offboarding.view";

    /**
     * Request the full tenant export and download it with its passphrase (BR-SAAS-018). Privileged; by default only
     * the Tenant Owner may use it ({@code yhrm.saas.lifecycle.export-owner-only}).
     */
    public static final String TENANT_EXPORT = "saas.tenant_export.execute";

    /** Place or release a legal hold on a data category or a data subject (BR-SAAS-082). Privileged. */
    public static final String LEGAL_HOLD_UPDATE = "saas.legal_hold.update";

    /** Run the retention job of the tenant as a dry run (report) or apply it (BR-SAAS-082). Privileged. */
    public static final String RETENTION_RUN = "saas.retention_run.execute";

    /** Schedule reports the user may run, delivered in-app or by e-mail (BR-SAAS-048). */
    public static final String REPORT_SCHEDULE_UPDATE = "saas.report_schedule.update";

    /** Request a sandbox copy of the tenant (BR-SAAS-031). Privileged. */
    public static final String SANDBOX_CREATE = "saas.sandbox.create";

    // ---------------------------------------------------------------- Phase 2: integration and analytics (dev4)

    /** The tenant's API clients (API keys, OAuth client-credentials clients) and their usage (BR-SAAS-056). */
    public static final String API_CLIENT_VIEW = "saas.api_client.view";

    /** Create, rotate, change and revoke API clients; the secret is shown once (BR-SAAS-056). Privileged. */
    public static final String API_CLIENT_UPDATE = "saas.api_client.update";

    /** Webhook subscriptions, the delivery log and the dead-letter list (BR-SAAS-058). */
    public static final String WEBHOOK_VIEW = "saas.webhook.view";

    /** Register, change, pause and delete webhook subscriptions; replay deliveries (BR-SAAS-058). Privileged. */
    public static final String WEBHOOK_UPDATE = "saas.webhook.update";

    /** The integration hub: connector catalogue, the tenant's connections and their runs (BR-SAAS-068). */
    public static final String INTEGRATION_VIEW = "saas.integration.view";

    /** Configure connections and their credentials, run and retry them (BR-SAAS-068). Privileged. */
    public static final String INTEGRATION_UPDATE = "saas.integration.update";

    /** The messaging channels (SMS brandname, Zalo OA / ZNS, push) and their delivery status (BR-SAAS-066). */
    public static final String MESSAGING_CHANNEL_VIEW = "saas.messaging_channel.view";

    /** Configure the messaging channels, provider credentials and templates (BR-SAAS-066). Privileged. */
    public static final String MESSAGING_CHANNEL_UPDATE = "saas.messaging_channel.update";

    /** Build, save and share designed reports (table / pivot / chart) on the governed datasets (BR-SAAS-049). */
    public static final String REPORT_DESIGN_CREATE = "saas.report_design.create";

    /** Role dashboards: see the dashboards shared with one's roles (BR-SAAS-050). */
    public static final String DASHBOARD_VIEW = "saas.dashboard.view";

    /** Create and change dashboards and share them with roles (BR-SAAS-050). */
    public static final String DASHBOARD_UPDATE = "saas.dashboard.update";

    /** The HR analytics pack: headcount trend, hires / leavers, turnover (BR-SAAS-051). */
    public static final String ANALYTICS_VIEW = "saas.analytics.view";

    /** White-label and custom domain settings (BR-SAAS-029/030): view. */
    public static final String WHITE_LABEL_VIEW = "saas.white_label.view";

    /** White-label branding, sender domain and custom domain (BR-SAAS-029/030): change. */
    public static final String WHITE_LABEL_UPDATE = "saas.white_label.update";

    /** Form layouts of the tenant (BR-SAAS-028): view the versions. */
    public static final String FORM_LAYOUT_VIEW = "saas.form_layout.view";

    /** Form layouts of the tenant (BR-SAAS-028): edit, publish, revert. */
    public static final String FORM_LAYOUT_UPDATE = "saas.form_layout.update";
}
