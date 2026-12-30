package vn.yourhrm.core.internal.application;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;

/**
 * The personal-data categories Core keeps (BR-SAAS-079, PDPL 2025 / Decree 13/2023 {@code [verify-legal]}): the data
 * map of {@code core} and {@code audit} for the SaaS inventory and DPIA. What the DSR handler does with each table is
 * in {@link CoreDsrCoverage}. Retention categories ({@code saas.retention_policy.data_category}) are Core's own codes;
 * the audit trail's retention is also enforced per category by Core (BR-CORE-094, legal floors) and documents follow
 * their own retention class (BR-CORE-104), so those carry no single category here.
 */
@Component
class CorePersonalDataCatalogue implements PersonalDataCatalogue {

    /** Retention categories of Core ({@code saas.retention_policy.data_category}). */
    static final String RET_USER_ACCOUNT = "CORE_USER_ACCOUNT";
    static final String RET_ACCESS_CONTROL = "CORE_ACCESS_CONTROL";
    static final String RET_NOTIFICATION = "CORE_NOTIFICATION";
    static final String RET_WORKFLOW = "CORE_WORKFLOW_EVIDENCE";
    static final String RET_IMPORT = "CORE_IMPORT_STAGING";

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<Category> categories() {
        return List.of(
                new Category("USER_ACCOUNT", "core", "Tài khoản người dùng", "User accounts", BASIC, "P2", CONTRACT,
                        "Đăng nhập, phân quyền và liên lạc công việc với người lao động",
                        "Sign-in, authorisation and work contact of the employee",
                        List.of("core.user_account.login", "core.user_account.display_name",
                                "core.user_account.email", "core.user_account.mobile",
                                "core.user_account.identity_id", "core.user_account.person_id",
                                "core.user_employment.person_id", "core.user_employment.employment_id"),
                        RET_USER_ACCOUNT, null),
                new Category("ACCESS_RIGHTS", "core", "Quyền truy cập, ủy quyền phê duyệt",
                        "Access rights and approval delegations", BASIC, "P1", LEGAL_OBLIGATION,
                        "Bảo đảm an toàn dữ liệu cá nhân (kiểm soát truy cập, phân tách nhiệm vụ)",
                        "Security of personal data (access control, segregation of duties)",
                        List.of("core.role_assignment.user_id", "core.role_assignment.scope_rule",
                                "core.role_grant_request.user_id", "core.role_grant_request.reason",
                                "core.approval_delegation.delegator_user_id",
                                "core.approval_delegation.delegate_user_id", "core.cost_centre.owner_user_id"),
                        RET_ACCESS_CONTROL, null),
                new Category("NOTIFICATION", "core", "Thông báo và tùy chọn nhận thông báo",
                        "Notifications and notification preferences", BASIC, "P2", CONTRACT,
                        "Gửi thông báo công việc cho người lao động", "Sending work notifications to the employee",
                        List.of("core.notification.title", "core.notification.body",
                                "core.notification_delivery.destination_masked",
                                "core.notification_preference.channels", "core.notification_user_setting.quiet_from",
                                "core.notification_user_setting.quiet_to"),
                        RET_NOTIFICATION, null),
                new Category("WORKFLOW", "core", "Yêu cầu và lịch sử phê duyệt", "Requests and approval history",
                        BASIC, "P2", CONTRACT, "Xử lý yêu cầu của người lao động; bằng chứng phê duyệt (BR-CORE-061)",
                        "Processing the employee's requests; approval evidence (BR-CORE-061)",
                        List.of("core.workflow_instance.request_summary", "core.workflow_instance.subject_person_id",
                                "core.workflow_instance.requester_user_id", "core.workflow_task.comment",
                                "core.workflow_action_log.comment", "core.workflow_action_log.client_ip",
                                "core.workflow_action_log.user_agent", "core.workflow_action_link.recipient_user_id"),
                        RET_WORKFLOW, null),
                new Category("DOCUMENT", "core", "Tài liệu về người lao động", "Documents about the employee",
                        SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Lưu hồ sơ lao động (hợp đồng, quyết định, giấy tờ) theo thời hạn của từng loại tài liệu",
                        "Keeping employment records for the retention of each document class",
                        List.of("core.document.subject_person_id", "core.document.title",
                                "core.document_version.file_name", "core.document_version.object_key",
                                "core.esign_request.signers", "core.esign_request.evidence"),
                        null, null),
                new Category("CUSTOM_FIELD", "core", "Trường tùy chỉnh do doanh nghiệp định nghĩa",
                        "Tenant-defined custom fields", SENSITIVE, "P3", CONTRACT,
                        "Thông tin bổ sung doanh nghiệp tự định nghĩa trên hồ sơ (mức PII theo từng trường)",
                        "Extra data the tenant defines on records (PII class per field)",
                        List.of("core.custom_field_value.value_text", "core.custom_field_value.value_num",
                                "core.custom_field_value.value_date", "core.custom_field_value.value_code",
                                "core.custom_field_value.value_enc"),
                        null, null),
                new Category("REORG_MAPPING", "core", "Danh sách nhân viên trong gói tái cơ cấu",
                        "Employees in reorganisation packages", BASIC, "P1", CONTRACT,
                        "Điều chuyển nhân viên khi tái cơ cấu tổ chức", "Moving employees in a reorganisation",
                        List.of("core.reorg_mapping.employment_id", "core.reorg_mapping.employee_no",
                                "core.reorg_mapping.employee_name"),
                        RET_WORKFLOW, null),
                new Category("IMPORT_STAGING", "core", "Dữ liệu import, số dư đầu kỳ đang xử lý",
                        "Staged import and opening-balance rows", SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Nhập dữ liệu ban đầu, bằng chứng go-live (số dư lương đầu kỳ)",
                        "Initial data load, go-live evidence (payroll opening balances)",
                        List.of("core.import_row.payload_enc", "core.import_row.preview",
                                "core.import_job.control_totals"),
                        RET_IMPORT, null),
                new Category("LEGAL_REPRESENTATIVE", "core", "Người đại diện theo pháp luật của pháp nhân",
                        "Legal representative of a legal entity", BASIC, "P1", LEGAL_OBLIGATION,
                        "Thông tin đăng ký doanh nghiệp, ký văn bản", "Company registration, signing documents",
                        List.of("core.legal_entity_version.legal_rep_name",
                                "core.legal_entity_version.legal_rep_signature_doc_id",
                                "core.legal_entity_version.legal_rep_id_doc_id"),
                        null, null),
                new Category("AUDIT_TRAIL", "core", "Nhật ký kiểm toán", "Audit trail", BASIC, "P2", LEGAL_OBLIGATION,
                        "Nhật ký truy cập và thay đổi dữ liệu, chống chối bỏ (BR-CORE-090..094)",
                        "Access and change log, non-repudiation (BR-CORE-090..094)",
                        List.of("audit.audit_event.actor_id", "audit.audit_event.client_ip",
                                "audit.audit_event.user_agent", "audit.audit_event.change"),
                        null, null));
    }
}
