package vn.yourhrm.recruitment.internal.candidate;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/**
 * Candidate files in Core's document service (C24, BR-REC-022, NFR-REC-004): {@value #FILE} for CVs and ordinary
 * documents, {@value #SENSITIVE} (RESTRICTED, view needs {@code rec.candidate.view_sensitive}) for health
 * certificates, judicial records and ID scans. The owner record is the candidate ({@value #OWNER}); candidates belong
 * to the tenant, not to a legal entity, so the target is the tenant (D-rec-dev2-09).
 */
@Component
public class CandidateDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String FILE = "REC_CANDIDATE_FILE";
    public static final String SENSITIVE = "REC_CANDIDATE_SENSITIVE";
    public static final String OWNER = "rec.candidate";
    static final Set<String> MEDIA = Set.of("application/pdf", "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "image/jpeg", "image/png",
            "text/plain");

    private final RecDb db;

    public CandidateDocuments(RecDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(
                new DocumentTypeDefinition(FILE, "rec", OWNER, "Hồ sơ ứng viên (CV, thư xin việc, bằng cấp ...)",
                        "Candidate files (CV, cover letter, degrees ...)", "CONFIDENTIAL", "CANDIDATE_FILE",
                        RecruitmentPermissions.CANDIDATE_VIEW, RecruitmentPermissions.CANDIDATE_MANAGE, MEDIA,
                        10L * 1024 * 1024),
                new DocumentTypeDefinition(SENSITIVE, "rec", OWNER,
                        "Giấy tờ nhạy cảm của ứng viên (giấy khám sức khỏe, lý lịch tư pháp, bản scan giấy tờ tùy thân)",
                        "Sensitive candidate documents (health certificate, judicial record, ID scan)", "RESTRICTED",
                        "CANDIDATE_SENSITIVE", RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE,
                        RecruitmentPermissions.CANDIDATE_MANAGE, MEDIA, 10L * 1024 * 1024));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    @Override
    @RecTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        boolean exists = db.jdbc().sql("select count(*) from rec.candidate where id = :id").param("id", ownerEntityId)
                .query(Integer.class).single() > 0;
        return exists ? Optional.of(AuthorizationTarget.tenant()) : Optional.empty();
    }
}
