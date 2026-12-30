package vn.yourhrm.recruitment.internal.offer;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTemplateCatalogue;
import vn.yourhrm.core.api.DocumentTemplateDefinition;
import vn.yourhrm.core.api.DocumentTemplateDefinition.MergeField;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.ApproverResolver;
import vn.yourhrm.shared.workflow.api.ProcessTypeCatalogue;
import vn.yourhrm.shared.workflow.api.ProcessTypeDefinition;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * What offers register in Core: the approval process type {@code rec.OFFER} (P11 "REC_OFFER", BR-REC-044), the
 * offer-letter document type and its template definition (BR-REC-045, C-03 information duty), and the owner resolver
 * that gives an offer's documents the access of its requisition's org unit.
 *
 * <p>Routing (BR-REC-044): the request carries the condition fields {@code gradeCode}, {@code outOfBand},
 * {@code classification} and {@code salaryBasis}; a tenant adds a definition with conditions in Core's designer (for
 * example an extra C&amp;B step when {@code outOfBand = true}). The vendor default is the line manager of the
 * requisition's org unit, then an HR administrator of the legal entity. The summary carries no amount (Core rule):
 * approvers open the offer, whose amounts need {@code rec.offer_compensation.view}.
 */
@Component
public class OfferCatalogues implements ProcessTypeCatalogue, DocumentTypeCatalogue, DocumentTemplateCatalogue,
        DocumentOwnerResolver {

    public static final String PROCESS_OFFER = "rec.OFFER";
    public static final String SUBJECT_TYPE = "rec.offer";
    public static final String LETTER_DOC = "REC_OFFER_LETTER";
    public static final String LETTER_TEMPLATE = "REC_OFFER_LETTER";

    private final RecDb db;

    public OfferCatalogues(RecDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<ProcessTypeDefinition> processTypes() {
        Map<String, Object> str = Map.of("type", "string");
        return List.of(new ProcessTypeDefinition(PROCESS_OFFER, "Phê duyệt thư mời nhận việc", "Offer approval",
                Map.of("type", "object", "properties", Map.of(
                        "candidateName", str, "openingTitle", str, "requisitionCode", str,
                        "offerVersion", Map.of("type", "integer"), "startDate", str, "gradeCode", str,
                        "classification", str, "salaryBasis", str, "outOfBand", Map.of("type", "boolean"),
                        "minorAtStart", Map.of("type", "boolean"))),
                List.of("gradeCode", "outOfBand", "classification", "salaryBasis"),
                Set.of(WorkflowAction.RETURN, WorkflowAction.REQUEST_INFO), false, false,
                List.of(new StepTemplate("manager", "Quản lý tuyển dụng duyệt", "Hiring manager approval",
                                ApproverResolver.of(ApproverResolver.Type.LINE_MANAGER), true),
                        new StepTemplate("hr", "Nhân sự duyệt", "HR approval",
                                ApproverResolver.of(ApproverResolver.Type.ROLE_IN_SCOPE, "roleCode", "HR_ADMIN"),
                                true))));
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(LETTER_DOC, "rec", SUBJECT_TYPE, "Thư mời nhận việc", "Offer letter",
                "CONFIDENTIAL", "CANDIDATE_FILE", RecruitmentPermissions.OFFER_COMPENSATION_VIEW,
                RecruitmentPermissions.OFFER_MANAGE, Set.of(), null));
    }

    /** Merge fields of the offer letter (C-03: job, workplace, salary, term, probation, expiry). */
    static final List<MergeField> FIELDS = List.of(
            MergeField.text("candidate.full_name", "Họ và tên ứng viên", "Candidate name", "Trần Thị Bình"),
            MergeField.text("job.title", "Vị trí", "Position", "Kỹ sư phần mềm"),
            MergeField.text("job.level", "Cấp bậc", "Job level", "COLLEGE_OR_ABOVE"),
            MergeField.text("offer.version", "Phiên bản thư mời", "Offer version", "1"),
            MergeField.text("offer.start_date", "Ngày bắt đầu làm việc", "Start date", "01/03/2027"),
            MergeField.text("offer.employment_type", "Hình thức làm việc", "Employment type", "FULL_TIME"),
            MergeField.text("offer.contract_type", "Loại hợp đồng", "Contract type", "INDEFINITE"),
            MergeField.text("offer.contract_term_months", "Thời hạn hợp đồng (tháng)", "Contract term (months)", ""),
            MergeField.text("offer.probation_days", "Thời gian thử việc (ngày)", "Probation (days)", "60"),
            MergeField.text("offer.probation_pct", "Lương thử việc (% lương)", "Probation pay (% of salary)", "85"),
            MergeField.text("offer.salary_basis", "Hình thức lương (GROSS/NET)", "Salary basis", "GROSS"),
            MergeField.text("offer.base_salary", "Lương cơ bản", "Base salary", "25.000.000 VND"),
            MergeField.text("offer.agreed_net", "Lương thực nhận thỏa thuận (NET)", "Agreed net salary", ""),
            MergeField.text("offer.allowances", "Phụ cấp (mỗi khoản một dòng)", "Allowances (one per line)",
                    "LUNCH: 730.000 VND/MONTHLY"),
            MergeField.text("offer.benefits", "Phúc lợi", "Benefits", "Bảo hiểm sức khỏe"),
            MergeField.text("offer.expires_on", "Hạn trả lời", "Answer by", "15/02/2027"));

    @Override
    public List<DocumentTemplateDefinition> templates() {
        return List.of(new DocumentTemplateDefinition(LETTER_TEMPLATE, "rec", "LETTER", "Thư mời nhận việc",
                "Offer letter", LETTER_DOC, FIELDS));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(SUBJECT_TYPE);
    }

    @Override
    @RecTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return db.jdbc().sql("""
                        select r.org_unit_id from rec.offer o
                          join rec.application a on a.tenant_id = o.tenant_id and a.id = o.application_id
                          join rec.job_opening j on j.tenant_id = a.tenant_id and j.id = a.job_opening_id
                          join rec.requisition r on r.tenant_id = j.tenant_id and r.id = j.requisition_id
                         where o.tenant_id = :t and o.id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", ownerEntityId).query(UUID.class)
                .optional().map(AuthorizationTarget.OrgUnit::new);
    }
}
