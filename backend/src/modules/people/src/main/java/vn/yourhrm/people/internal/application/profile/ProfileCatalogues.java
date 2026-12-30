package vn.yourhrm.people.internal.application.profile;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.SummarySchemas;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What the phase-2 profile stream registers with Core (Dev2 ppl-p2): the approval of ESS personal-data changes
 * (BR-PPL-022), its settings, the certificate expiry alert (BR-PPL-019) and the document types of certificate scans
 * and change evidence, with their owner resolver (the person's most relevant employment, so HR scope and the
 * employee's SELF scope both apply).
 */
@Component
public class ProfileCatalogues implements ProcessTypeCatalogue, SettingCatalogue, NotificationTemplateCatalogue,
        DocumentTypeCatalogue, DocumentOwnerResolver {

    /** Owner type of change evidence: the owner id is the person. */
    public static final String OWNER_CHANGE_EVIDENCE = "hr.personal_change_evidence";

    private final HrDb db;
    private final BusinessClock clock;

    public ProfileCatalogues(HrDb db, BusinessClock clock) {
        this.db = db;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        return List.of(new ProcessTypeDefinition(ProfileKeys.PROCESS_PERSONAL_CHANGE, "Thay đổi thông tin cá nhân",
                "Personal data change",
                SummarySchemas.aboutEmployee(Map.of(
                        "requestType", Map.of("type", "string"),
                        "changedFields", Map.of("type", "array", "items", Map.of("type", "string")),
                        "effectiveDate", Map.of("type", "string"),
                        "hasEvidence", Map.of("type", "boolean"),
                        "channel", Map.of("type", "string", "enum", List.of("ESS", "HR")))),
                List.of("requestType"), Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("hr", "Nhân sự duyệt", "HR approval",
                        ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"), true))));
    }

    @Override
    public List<SettingDefinition> settings() {
        Set<String> levels = Set.of("TENANT", "LEGAL_ENTITY");
        return List.of(
                new SettingDefinition(ProfileKeys.SETTING_EMERGENCY_MIN, "INT", List.of(), 1, levels, false, false,
                        "Số người liên hệ khẩn cấp tối thiểu của nhân viên đang làm việc",
                        "Minimum emergency contacts of an active employee"),
                new SettingDefinition(ProfileKeys.SETTING_CERT_ALERT_DAYS, "INT", List.of(), 30, levels, false, false,
                        "Số ngày cảnh báo trước khi chứng chỉ / giấy phép hành nghề hết hạn",
                        "Days before a certificate or licence expires to alert"),
                new SettingDefinition(ProfileKeys.SETTING_ESS_DIRECT_TYPES, "JSON", List.of(),
                        ProfileKeys.DEFAULT_DIRECT_TYPES, Set.of("TENANT"), false, false,
                        "Nhóm thông tin nhân viên tự cập nhật trực tiếp (không cần duyệt)",
                        "Personal data groups employees update directly (no approval)"),
                new SettingDefinition(ProfileKeys.SETTING_ESS_EVIDENCE_TYPES, "JSON", List.of(),
                        ProfileKeys.DEFAULT_EVIDENCE_TYPES, Set.of("TENANT"), false, false,
                        "Nhóm thông tin bắt buộc kèm tệp minh chứng khi yêu cầu thay đổi",
                        "Personal data groups whose change requests need a supporting file"));
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> cert = List.of(new Placeholder("employeeNo", Kind.TEXT),
                new Placeholder("certificateName", Kind.TEXT), new Placeholder("expiryDate", Kind.DATE),
                new Placeholder("daysLeft", Kind.NUMBER));
        String certVi = "Chứng chỉ / giấy phép \"{{certificateName}}\" của nhân viên {{employeeNo}} hết hạn ngày "
                + "{{expiryDate}} (còn {{daysLeft}} ngày).";
        String certEn = "Certificate / licence \"{{certificateName}}\" of employee {{employeeNo}} expires on "
                + "{{expiryDate}} ({{daysLeft}} days left).";
        List<Placeholder> change = List.of(new Placeholder("requestType", Kind.TEXT),
                new Placeholder("outcome", Kind.TEXT));
        String chVi = "Yêu cầu thay đổi thông tin cá nhân ({{requestType}}) của bạn: {{outcome}}.";
        String chEn = "Your personal data change request ({{requestType}}): {{outcome}}.";
        return List.of(
                tpl(ProfileKeys.EVENT_CERT_EXPIRING, "REMINDER", "IN_APP", "vi-VN", "Chứng chỉ sắp hết hạn", certVi, cert),
                tpl(ProfileKeys.EVENT_CERT_EXPIRING, "REMINDER", "IN_APP", "en-US", "Certificate expiring", certEn, cert),
                tpl(ProfileKeys.EVENT_CERT_EXPIRING, "REMINDER", "EMAIL", "vi-VN", "Chứng chỉ sắp hết hạn",
                        certVi + " {{deepLink}}", cert),
                tpl(ProfileKeys.EVENT_CERT_EXPIRING, "REMINDER", "EMAIL", "en-US", "Certificate expiring",
                        certEn + " {{deepLink}}", cert),
                tpl(ProfileKeys.EVENT_CHANGE_DECIDED, "WORKFLOW", "IN_APP", "vi-VN", "Kết quả yêu cầu thay đổi thông tin",
                        chVi, change),
                tpl(ProfileKeys.EVENT_CHANGE_DECIDED, "WORKFLOW", "IN_APP", "en-US", "Personal data change decided",
                        chEn, change));
    }

    private static NotificationTemplateDefinition tpl(String event, String category, String channel, String locale,
            String subject, String body, List<Placeholder> ph) {
        return new NotificationTemplateDefinition(event, category, false, channel, locale, subject, body, "TEXT", ph,
                false);
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        Set<String> media = Set.of("application/pdf", "image/jpeg", "image/png");
        return List.of(
                new DocumentTypeDefinition(ProfileKeys.DOC_CERTIFICATE_SCAN, "hr", ProfileKeys.OWNER_CERTIFICATE,
                        "Bản scan chứng chỉ / giấy phép hành nghề", "Certificate / licence scan", "CONFIDENTIAL",
                        "EMPLOYEE_FILE", PeoplePermissions.EMPLOYEE_VIEW, PeoplePermissions.PERSON_UPDATE, media, null),
                new DocumentTypeDefinition(ProfileKeys.DOC_CHANGE_EVIDENCE, "hr", OWNER_CHANGE_EVIDENCE,
                        "Minh chứng yêu cầu thay đổi thông tin cá nhân", "Personal data change evidence",
                        "CONFIDENTIAL", "EMPLOYEE_FILE", PeoplePermissions.ESS_VIEW, PeoplePermissions.ESS_REQUEST,
                        media, null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(ProfileKeys.OWNER_CERTIFICATE, OWNER_CHANGE_EVIDENCE);
    }

    @Override
    @HrTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        UUID tenant = TenantContext.current().tenantId();
        Optional<UUID> person = switch (ownerEntityType) {
            case ProfileKeys.OWNER_CERTIFICATE -> db.jdbc()
                    .sql("select person_id from hr.certificate where tenant_id = :t and id = :id")
                    .param("t", tenant).param("id", ownerEntityId).query(UUID.class).optional();
            case OWNER_CHANGE_EVIDENCE -> Optional.of(ownerEntityId);
            default -> Optional.empty();
        };
        return person.map(p -> personTarget(tenant, p));
    }

    /** The person's most relevant employment (live first, latest hire); the tenant when the person has none. */
    public AuthorizationTarget personTarget(UUID tenant, UUID personId) {
        return db.jdbc().sql("""
                        select e.id, e.legal_entity_id, pa.org_unit_id, pa.location_id from hr.employment e
                          left join lateral (select x.org_unit_id, x.location_id from hr.assignment x
                                              where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                                and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                              order by (x.valid_during @> cast(:d as date)) desc, x.valid_from desc
                                              limit 1) pa on true
                         where e.tenant_id = :t and e.person_id = :p and e.status <> 'CANCELLED'
                         order by (e.status in ('PRE_HIRE','ACTIVE','SUSPENDED')) desc, e.hire_date desc limit 1""")
                .param("t", tenant).param("p", personId).param("d", clock.today())
                .query((rs, n) -> (AuthorizationTarget) new AuthorizationTarget.Employee(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getObject(4, UUID.class)))
                .optional().orElse(AuthorizationTarget.tenant());
    }
}
