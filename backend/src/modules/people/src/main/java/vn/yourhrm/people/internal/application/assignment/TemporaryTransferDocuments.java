package vn.yourhrm.people.internal.application.assignment;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The employee's written consent to a temporary transfer over the yearly limit (Labour Code art. 29, BR-PPL-035):
 * a scan uploaded to Core's document service <em>before</em> the job-change request, so it belongs to the employment
 * ({@code hr.employment}), not to the assignment version that does not exist yet. Access follows the employment.
 */
@Component
public class TemporaryTransferDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver {

    /** Document type of the consent scan. */
    public static final String CONSENT_DOC = "HR_TEMP_TRANSFER_CONSENT";
    /** Owner record of the consent scan: the employment being transferred. */
    public static final String OWNER = "hr.employment";
    /** Document statuses a consent may have when it is referenced (a fresh upload is still being scanned). */
    static final Set<String> USABLE_STATUSES = Set.of("ACTIVE", "PENDING_SCAN");

    private final EmployeeAccess access;
    private final BusinessClock clock;

    public TemporaryTransferDocuments(EmployeeAccess access, BusinessClock clock) {
        this.access = access;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(CONSENT_DOC, "hr", OWNER,
                "Văn bản đồng ý tạm chuyển làm công việc khác", "Temporary transfer consent", "CONFIDENTIAL",
                "EMPLOYEE_FILE", PeoplePermissions.EMPLOYEE_VIEW, PeoplePermissions.ASSIGNMENT_UPDATE,
                Set.of("application/pdf", "image/jpeg", "image/png"), null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    @Override
    @HrTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return access.target(ownerEntityId, clock.today()).map(AuthorizationTarget.class::cast);
    }
}
