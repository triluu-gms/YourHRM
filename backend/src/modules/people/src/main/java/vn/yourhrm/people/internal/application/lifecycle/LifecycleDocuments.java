package vn.yourhrm.people.internal.application.lifecycle;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The document types of the lifecycle and discipline streams (Dev3 ppl-p2) and their owner resolution (BR-CORE-101):
 * every owner record belongs to one employment, so access follows the employee (HR scope, SELF for the employee's own
 * uploads). Uploads are made by the owning service after its own check ({@code Documents.trustedUpload}); Core
 * re-checks the view permission on download.
 */
@Component
public class LifecycleDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String DOC_CHECKLIST_EVIDENCE = "HR_CHECKLIST_EVIDENCE";
    public static final String DOC_PREBOARDING = "HR_PREBOARDING_DOCUMENT";
    public static final String DOC_HANDOVER = "HR_OFFBOARDING_HANDOVER";
    public static final String DOC_OBLIGATION = "HR_POST_SEPARATION_PROOF";
    public static final String DOC_DISCIPLINE = "HR_DISCIPLINE_RECORD";
    public static final String DOC_LIABILITY = "HR_LIABILITY_RECORD";
    public static final String DOC_REWARD = "HR_REWARD_RECORD";

    public static final String OWNER_CHECKLIST_TASK = "hr.checklist_task";
    public static final String OWNER_PREBOARDING_ITEM = "hr.preboarding_item";
    public static final String OWNER_HANDOVER = "hr.offboarding_handover";
    public static final String OWNER_OBLIGATION = "hr.post_separation_obligation";
    public static final String OWNER_DISCIPLINE = "hr.discipline_case";
    public static final String OWNER_LIABILITY = "hr.liability_case";
    public static final String OWNER_REWARD = "hr.reward";

    private static final Set<String> FILES = Set.of("application/pdf", "image/jpeg", "image/png");

    /** owner type -> SQL returning the employment of the record ({@code :t}, {@code :id}). */
    private static final Map<String, String> EMPLOYMENT_OF = Map.of(
            OWNER_CHECKLIST_TASK, """
                    select c.employment_id from hr.checklist_task k
                      join hr.checklist c on c.tenant_id = k.tenant_id and c.id = k.checklist_id
                     where k.tenant_id = :t and k.id = :id""",
            OWNER_PREBOARDING_ITEM, """
                    select i.employment_id from hr.preboarding_item i where i.tenant_id = :t and i.id = :id""",
            OWNER_HANDOVER, "select employment_id from hr.offboarding_handover where tenant_id = :t and id = :id",
            OWNER_OBLIGATION, "select employment_id from hr.post_separation_obligation where tenant_id = :t and id = :id",
            OWNER_DISCIPLINE, "select employment_id from hr.discipline_case where tenant_id = :t and id = :id",
            OWNER_LIABILITY, "select employment_id from hr.liability_case where tenant_id = :t and id = :id",
            OWNER_REWARD, "select employment_id from hr.reward where tenant_id = :t and id = :id");

    private final HrDb db;
    private final EmployeeAccess access;
    private final BusinessClock clock;

    public LifecycleDocuments(HrDb db, EmployeeAccess access, BusinessClock clock) {
        this.db = db;
        this.access = access;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(
                type(DOC_CHECKLIST_EVIDENCE, OWNER_CHECKLIST_TASK, "Tệp kèm đầu việc checklist",
                        "Checklist task evidence", "CONFIDENTIAL", PeoplePermissions.CHECKLIST_VIEW,
                        PeoplePermissions.CHECKLIST_UPDATE),
                type(DOC_PREBOARDING, OWNER_PREBOARDING_ITEM, "Giấy tờ người sắp nhận việc gửi",
                        "Pre-hire document", "RESTRICTED", PeoplePermissions.PREBOARDING_VIEW,
                        PeoplePermissions.PREBOARDING_MANAGE),
                type(DOC_HANDOVER, OWNER_HANDOVER, "Biên bản bàn giao khi nghỉ việc", "Offboarding hand-over minutes",
                        "CONFIDENTIAL", PeoplePermissions.OFFBOARDING_VIEW, PeoplePermissions.OFFBOARDING_UPDATE),
                type(DOC_OBLIGATION, OWNER_OBLIGATION, "Chứng từ nghĩa vụ sau nghỉ việc",
                        "Post-separation obligation proof", "CONFIDENTIAL", PeoplePermissions.POST_SEPARATION_VIEW,
                        PeoplePermissions.POST_SEPARATION_UPDATE),
                type(DOC_DISCIPLINE, OWNER_DISCIPLINE, "Hồ sơ xử lý kỷ luật", "Discipline record", "RESTRICTED",
                        PeoplePermissions.DISCIPLINE_VIEW, PeoplePermissions.DISCIPLINE_UPDATE),
                type(DOC_LIABILITY, OWNER_LIABILITY, "Hồ sơ bồi thường thiệt hại", "Material liability record",
                        "RESTRICTED", PeoplePermissions.LIABILITY_VIEW, PeoplePermissions.LIABILITY_UPDATE),
                type(DOC_REWARD, OWNER_REWARD, "Hồ sơ khen thưởng", "Reward record", "CONFIDENTIAL",
                        PeoplePermissions.REWARD_VIEW, PeoplePermissions.REWARD_UPDATE));
    }

    private static DocumentTypeDefinition type(String code, String owner, String vi, String en, String conf,
            String view, String manage) {
        return new DocumentTypeDefinition(code, "hr", owner, vi, en, conf, "EMPLOYEE_FILE", view, manage, FILES,
                null);
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return EMPLOYMENT_OF.keySet();
    }

    @Override
    @HrTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        String sql = EMPLOYMENT_OF.get(ownerEntityType);
        if (sql == null) {
            return Optional.empty();
        }
        return db.jdbc().sql(sql).param("t", TenantContext.current().tenantId()).param("id", ownerEntityId)
                .query(UUID.class).optional()
                .flatMap(e -> access.target(e, clock.today())).map(AuthorizationTarget.class::cast);
    }
}
