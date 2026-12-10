package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's own document types and the owner resolver of its records: evidence of legal-entity master data (e.g. the OA /
 * OD rate decision), the legal entity's letterhead and seal images (BR-CORE-102), the company logo (BR-CORE-001) and
 * uploaded import files.
 */
@Component
public class CoreDocumentTypes implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String EVIDENCE = "EVIDENCE";
    public static final String LE_LETTERHEAD = "LE_LETTERHEAD";
    public static final String LE_SEAL = "LE_SEAL";
    /** BR-CORE-002: the legal representative's signature image and identity document. */
    public static final String LE_REP_SIGNATURE = "LE_REP_SIGNATURE";
    public static final String LE_REP_ID_DOCUMENT = "LE_REP_ID_DOCUMENT";
    public static final String IMPORT_FILE = "IMPORT_FILE";
    public static final String COMPANY_LOGO = "COMPANY_LOGO";
    public static final String LEGAL_ENTITY = "core.legal_entity";
    public static final String COMPANY_GROUP = "core.company_group";
    public static final String IMPORT_JOB = "core.import_job";
    /** Files attached to an approval action or comment (BR-CORE-054), owned by the workflow instance. */
    public static final String WORKFLOW_ATTACHMENT = "WORKFLOW_ATTACHMENT";
    public static final String WORKFLOW_INSTANCE = "core.workflow_instance";
    static final Set<String> IMAGES = Set.of("image/png", "image/jpeg");

    private final JdbcClient jdbc;

    public CoreDocumentTypes(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(
                new DocumentTypeDefinition(EVIDENCE, "core", LEGAL_ENTITY, "Tài liệu chứng minh của pháp nhân",
                        "Legal entity evidence", "INTERNAL", "COMPANY_RECORDS", CorePermissions.LEGAL_ENTITY_VIEW,
                        CorePermissions.LEGAL_ENTITY_UPDATE, Set.of(), null),
                new DocumentTypeDefinition(LE_LETTERHEAD, "core", LEGAL_ENTITY, "Tiêu đề thư của pháp nhân",
                        "Legal entity letterhead", "INTERNAL", "COMPANY_RECORDS", CorePermissions.LEGAL_ENTITY_VIEW,
                        CorePermissions.LEGAL_ENTITY_UPDATE, IMAGES, 2L * 1024 * 1024),
                new DocumentTypeDefinition(LE_SEAL, "core", LEGAL_ENTITY, "Hình con dấu của pháp nhân",
                        "Legal entity seal image", "RESTRICTED", "COMPANY_RECORDS", CorePermissions.LEGAL_ENTITY_UPDATE,
                        CorePermissions.LEGAL_ENTITY_UPDATE, IMAGES, 2L * 1024 * 1024),
                new DocumentTypeDefinition(LE_REP_SIGNATURE, "core", LEGAL_ENTITY,
                        "Chữ ký người đại diện theo pháp luật", "Legal representative's signature", "RESTRICTED",
                        "COMPANY_RECORDS", CorePermissions.LEGAL_ENTITY_UPDATE, CorePermissions.LEGAL_ENTITY_UPDATE,
                        IMAGES, 2L * 1024 * 1024),
                // the file holds P3 identity data: RESTRICTED, read and written by legal-entity editors only
                new DocumentTypeDefinition(LE_REP_ID_DOCUMENT, "core", LEGAL_ENTITY,
                        "Giấy tờ tùy thân của người đại diện theo pháp luật",
                        "Legal representative's identity document", "RESTRICTED", "COMPANY_RECORDS",
                        CorePermissions.LEGAL_ENTITY_UPDATE, CorePermissions.LEGAL_ENTITY_UPDATE,
                        Set.of("image/png", "image/jpeg", "application/pdf"), 5L * 1024 * 1024),
                // PUBLIC: every user of the tenant sees it in the app shell (CompanyGroupService.logo)
                new DocumentTypeDefinition(COMPANY_LOGO, "core", COMPANY_GROUP, "Logo công ty", "Company logo",
                        "PUBLIC", "COMPANY_RECORDS", CorePermissions.COMPANY_GROUP_VIEW,
                        CorePermissions.COMPANY_GROUP_UPDATE, IMAGES, 1024L * 1024),
                new DocumentTypeDefinition(IMPORT_FILE, "core", IMPORT_JOB, "Tệp import", "Import file", "CONFIDENTIAL",
                        "IMPORT_STAGING", CorePermissions.IMPORT_VIEW, CorePermissions.IMPORT_VIEW,
                        Set.of(DocumentService.XLSX, "text/csv"), null),
                // the requester and the approvers reach them through the request (WorkflowAttachmentService); the
                // generic document API follows core.workflow.view on the request's unit / LE. Size and media types:
                // the tenant's upload settings. CONFIDENTIAL: evidence such as a medical note, downloads are audited
                new DocumentTypeDefinition(WORKFLOW_ATTACHMENT, "core", WORKFLOW_INSTANCE, "Tệp đính kèm phê duyệt",
                        "Approval attachment", "CONFIDENTIAL", "WORKFLOW_RECORDS", CorePermissions.WORKFLOW_VIEW,
                        CorePermissions.WORKFLOW_VIEW, Set.of(), null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(LEGAL_ENTITY, COMPANY_GROUP, WORKFLOW_INSTANCE);
    }

    /** A legal entity is its own target; the company profile is tenant-wide and must be this tenant's own. */
    @Override
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        if (WORKFLOW_INSTANCE.equals(ownerEntityType)) {
            return jdbc.sql("select org_unit_id, legal_entity_id from core.workflow_instance where tenant_id = :t and id = :id")
                    .param("t", TenantContext.current().tenantId()).param("id", ownerEntityId)
                    .query((rs, n) -> {
                        UUID unit = rs.getObject(1, UUID.class);
                        UUID le = rs.getObject(2, UUID.class);
                        return unit != null ? (AuthorizationTarget) new AuthorizationTarget.OrgUnit(unit)
                                : le != null ? new AuthorizationTarget.LegalEntity(le) : AuthorizationTarget.tenant();
                    })
                    .optional();
        }
        if (COMPANY_GROUP.equals(ownerEntityType)) {
            boolean exists = jdbc.sql("select exists (select 1 from core.company_group where tenant_id = :t and id = :id)")
                    .param("t", TenantContext.current().tenantId()).param("id", ownerEntityId)
                    .query(Boolean.class).single();
            return exists ? Optional.of(AuthorizationTarget.tenant()) : Optional.empty();
        }
        return Optional.of(new AuthorizationTarget.LegalEntity(ownerEntityId));
    }
}
