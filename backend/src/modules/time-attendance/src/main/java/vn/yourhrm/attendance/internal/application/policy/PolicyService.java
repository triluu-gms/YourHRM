package vn.yourhrm.attendance.internal.application.policy;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.InvalidRules;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.AssignmentRow;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.NewAssignment;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.SetRow;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.Subject;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Policy sets and their effective-dated assignment (BR-ATT-083): create / change a set of one kind (rules validated
 * and stored in canonical form), assign it to the tenant, a legal entity, an employee group, an org unit or one
 * employment from a date, end or remove an assignment, and show which set applies to an employment on a date.
 *
 * <p>A changed set or assignment applies to days computed afterwards: days already computed are recomputed by the
 * next recalculation (the policy is part of the day's inputs hash) unless their period is CLOSED / LOCKED (retro).
 * An assignment that started in the past cannot be removed once days of a closed period used it: it is ended instead.
 */
@Service
public class PolicyService {

    public static final List<String> TARGET_TYPES = PolicyRules.TARGET_PRECEDENCE;

    public record SetInput(String kind, String code, String nameVi, String nameEn, Map<String, Object> rules,
            String status, Integer version) {
    }

    public record AssignmentInput(String kind, UUID policySetId, String targetType, UUID legalEntityId,
            UUID orgUnitId, String employeeGroup, UUID employmentId, LocalDate validFrom, LocalDate validTo,
            String note) {
    }

    /** What applies to an employment on a date, per kind (null when no set: phase-1 behaviour). */
    public record EffectiveView(UUID employmentId, LocalDate date, UUID legalEntityId, UUID orgUnitId,
            String employeeGroup, Map<String, SetRow> sets) {
    }

    private final PolicyStore store;
    private final AuthorizationService authz;
    private final OtAgreementService agreements; // Dev3 ta-p2-r2 (D-ta-dev3-04)

    public PolicyService(PolicyStore store, AuthorizationService authz, OtAgreementService agreements) {
        this.store = store;
        this.authz = authz;
        this.agreements = agreements;
    }

    // ================================================================================================= sets

    @AttTransactional
    public SetRow createSet(SetInput in) {
        String kind = kind(in.kind());
        String code = in.code() == null ? "" : in.code().strip().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z0-9_\\-]{1,40}$")) {
            throw ApiException.unprocessable("invalid-code", "The code has 1-40 letters, digits, '_' or '-'");
        }
        if (store.setByCode(kind, code).isPresent()) {
            throw ApiException.conflict("policy-set-code-taken", "A " + kind + " policy set " + code + " exists");
        }
        UUID id = store.insertSet(kind, code, name(in.nameVi()), blankToNull(in.nameEn()), rules(kind, in.rules()));
        return store.set(id).orElseThrow();
    }

    @AttTransactional
    public SetRow updateSet(UUID id, SetInput in) {
        SetRow r = store.set(id).orElseThrow(() -> ApiException.notFound("Policy set", id));
        String status = in.status() == null ? r.status() : in.status().strip().toUpperCase(Locale.ROOT);
        if (!List.of("ACTIVE", "INACTIVE").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        int version = in.version() == null ? r.version() : in.version();
        // Dev3 ta-p2-r2 (D-ta-dev3-04): a set switched to AUTO must not be in force where no overtime agreement is
        if (in.rules() != null && "ACTIVE".equals(status)) {
            Map<String, Object> next = rules(r.kind(), in.rules());
            if (autoDetection(r.kind(), next)) {
                for (AssignmentRow a : store.assignments(r.kind(), id)) {
                    checkAutoAgreement(a.targetType(), a.legalEntityId(), a.employmentId(), a.validFrom());
                }
            }
        }
        // end Dev3 ta-p2-r2
        if (!store.updateSet(id, version, in.nameVi() == null ? r.nameVi() : name(in.nameVi()),
                in.nameEn() == null ? r.nameEn() : blankToNull(in.nameEn()),
                in.rules() == null ? r.rules() : rules(r.kind(), in.rules()), status)) {
            throw ApiException.conflict("stale-version", "The policy set was changed meanwhile; reload it");
        }
        return store.set(id).orElseThrow();
    }

    @AttTransactional(readOnly = true)
    public List<SetRow> sets(String kind) {
        return store.sets(kind == null || kind.isBlank() ? null : kind(kind));
    }

    @AttTransactional(readOnly = true)
    public SetRow set(UUID id) {
        return store.set(id).orElseThrow(() -> ApiException.notFound("Policy set", id));
    }

    // ========================================================================================== assignments

    @AttTransactional
    public AssignmentRow assign(AssignmentInput in) {
        String kind = kind(in.kind());
        SetRow set = store.set(in.policySetId()).orElseThrow(() -> ApiException.notFound("Policy set",
                in.policySetId()));
        if (!set.kind().equals(kind)) {
            throw ApiException.unprocessable("policy-kind-mismatch", "The policy set is of kind " + set.kind());
        }
        if (in.validFrom() == null || (in.validTo() != null && !in.validTo().isAfter(in.validFrom()))) {
            throw ApiException.unprocessable("invalid-period", "Give validFrom, and validTo after it (exclusive)");
        }
        String target = in.targetType() == null ? "" : in.targetType().strip().toUpperCase(Locale.ROOT);
        String group = blankToNull(in.employeeGroup());
        boolean ok = switch (target) {
            case "TENANT" -> in.legalEntityId() == null && in.orgUnitId() == null && group == null
                    && in.employmentId() == null;
            case "LEGAL_ENTITY" -> in.legalEntityId() != null && in.orgUnitId() == null && group == null
                    && in.employmentId() == null;
            case "EMPLOYEE_GROUP" -> group != null && in.orgUnitId() == null && in.employmentId() == null;
            case "ORG_UNIT" -> in.orgUnitId() != null && group == null && in.employmentId() == null;
            case "EMPLOYMENT" -> in.employmentId() != null && in.legalEntityId() == null && in.orgUnitId() == null
                    && group == null;
            default -> false;
        };
        if (!ok) {
            throw ApiException.unprocessable("invalid-target", "Target " + target + ": give exactly its key (" +
                    "TENANT: none, LEGAL_ENTITY: legalEntityId, EMPLOYEE_GROUP: employeeGroup [+ legalEntityId], "
                    + "ORG_UNIT: orgUnitId [+ legalEntityId], EMPLOYMENT: employmentId)");
        }
        checkTargetScope(target, in.legalEntityId(), in.employmentId(), in.validFrom());
        // Dev3 ta-p2-r2 (D-ta-dev3-04): AUTO overtime detection only where a collective overtime agreement is in force
        if (autoDetection(kind, set.rules())) {
            checkAutoAgreement(target, in.legalEntityId(), in.employmentId(), in.validFrom());
        }
        // end Dev3 ta-p2-r2
        try {
            UUID id = store.insertAssignment(new NewAssignment(kind, set.id(), target, in.legalEntityId(),
                    in.orgUnitId(), group, in.employmentId(), in.validFrom(), in.validTo(), blankToNull(in.note())));
            return store.assignment(id).orElseThrow();
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("policy-assignment-overlap",
                    "Another " + kind + " policy set is already assigned to this target in the period");
        }
    }

    /** Ends an assignment: it applies up to {@code validTo} (exclusive). */
    @AttTransactional
    public AssignmentRow end(UUID id, LocalDate validTo, Integer version) {
        AssignmentRow a = store.assignment(id).orElseThrow(() -> ApiException.notFound("Policy assignment", id));
        checkTargetScope(a.targetType(), a.legalEntityId(), a.employmentId(), a.validFrom());
        if (validTo == null || !validTo.isAfter(a.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after " + a.validFrom());
        }
        if (!store.endAssignment(id, version == null ? a.version() : version, validTo)) {
            throw ApiException.conflict("stale-version", "The assignment was changed meanwhile; reload it");
        }
        return store.assignment(id).orElseThrow();
    }

    /** Removes an assignment that has not started yet (a started one is ended instead, to keep its history). */
    @AttTransactional
    public void remove(UUID id, Integer version, LocalDate today) {
        AssignmentRow a = store.assignment(id).orElseThrow(() -> ApiException.notFound("Policy assignment", id));
        checkTargetScope(a.targetType(), a.legalEntityId(), a.employmentId(), a.validFrom());
        if (!a.validFrom().isAfter(today)) {
            throw ApiException.conflict("policy-assignment-started",
                    "The assignment is already in force; end it instead of removing it");
        }
        if (!store.deleteAssignment(id, version == null ? a.version() : version)) {
            throw ApiException.conflict("stale-version", "The assignment was changed meanwhile; reload it");
        }
    }

    @AttTransactional(readOnly = true)
    public List<AssignmentRow> assignments(String kind, UUID policySetId) {
        return store.assignments(kind == null || kind.isBlank() ? null : kind(kind), policySetId);
    }

    /** The set of each kind that applies to the employment on {@code date}. */
    @AttTransactional(readOnly = true)
    public EffectiveView effective(UUID employmentId, LocalDate date) {
        Subject s = store.subject(employmentId, date).orElseThrow(() -> ApiException.notFound("Employment",
                employmentId));
        if (!authz.can(AttendancePermissions.POLICY_VIEW, new AuthorizationTarget.Employee(employmentId,
                s.legalEntityId(), s.orgUnitId(), null), date)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "Employment " + employmentId + " is outside your data scope");
        }
        Map<String, SetRow> sets = new java.util.TreeMap<>();
        for (String k : PolicyRules.KINDS) {
            sets.put(k, store.resolve(k, s, date).orElse(null));
        }
        return new EffectiveView(employmentId, date, s.legalEntityId(), s.orgUnitId(), s.employeeGroup(), sets);
    }

    // ============================================================================================== helpers

    // Dev3 ta-p2-r2 (D-ta-dev3-04)
    private static boolean autoDetection(String kind, Map<String, Object> rules) {
        return PolicyRules.OT_DETECTION.equals(kind) && rules != null && "AUTO".equals(rules.get("mode"));
    }

    /**
     * An OT_DETECTION set in AUTO mode approves detected overtime without the employee's own action (BLLĐ Art. 107(2)):
     * its target must belong to one legal entity (the legal entity itself, a group / unit limited to it, or an
     * employment) and that legal entity must have a collective overtime agreement in force on {@code validFrom}.
     */
    private void checkAutoAgreement(String target, UUID legalEntityId, UUID employmentId, LocalDate validFrom) {
        UUID le = legalEntityId;
        if ("EMPLOYMENT".equals(target)) {
            le = store.subject(employmentId, validFrom).map(Subject::legalEntityId).orElse(null);
        }
        if (le == null) {
            throw ApiException.unprocessable("ot-auto-needs-legal-entity", "An AUTO overtime detection policy is"
                    + " assigned per legal entity (or to a group / unit limited to one, or an employment): each legal"
                    + " entity needs its own collective overtime agreement");
        }
        if (agreements.inForce(le, validFrom).isEmpty()) {
            throw ApiException.unprocessable("ot-agreement-required", "AUTO overtime detection needs a collective"
                    + " overtime agreement of the legal entity in force on " + validFrom + " (BLLĐ 2019 Art. 107);"
                    + " use CONFIRM instead", Map.of("legalEntityId", le.toString(), "date", validFrom.toString()));
        }
    }
    // end Dev3 ta-p2-r2

    private void checkTargetScope(String target, UUID legalEntityId, UUID employmentId, LocalDate date) {
        boolean ok;
        if ("EMPLOYMENT".equals(target)) {
            Subject s = store.subject(employmentId, date).orElseThrow(() -> ApiException.notFound("Employment",
                    employmentId));
            ok = authz.can(AttendancePermissions.POLICY_UPDATE, new AuthorizationTarget.Employee(employmentId,
                    s.legalEntityId(), s.orgUnitId(), null), date);
        } else if (legalEntityId != null) {
            ok = authz.can(AttendancePermissions.POLICY_UPDATE, new AuthorizationTarget.LegalEntity(legalEntityId));
        } else {
            // TENANT, or a group / unit row for every legal entity: tenant-wide only
            ok = authz.scopeFor(AttendancePermissions.POLICY_UPDATE, date).tenantWide();
        }
        if (!ok) {
            throw new ApiException(HttpStatus.FORBIDDEN, "target-not-in-scope",
                    "The assignment target is outside your data scope");
        }
    }

    private static String kind(String k) {
        String v = k == null ? "" : k.strip().toUpperCase(Locale.ROOT);
        if (!PolicyRules.KINDS.contains(v)) {
            throw ApiException.unprocessable("invalid-policy-kind", "The kind is one of " + new java.util.TreeSet<>(
                    PolicyRules.KINDS));
        }
        return v;
    }

    private static Map<String, Object> rules(String kind, Map<String, Object> raw) {
        try {
            return PolicyRules.canonical(kind, raw == null ? Map.of() : raw);
        } catch (InvalidRules e) {
            throw ApiException.unprocessable("invalid-policy-rules", e.getMessage(), Map.of("field", e.field()));
        }
    }

    private static String name(String n) {
        if (n == null || n.isBlank() || n.strip().length() > 200) {
            throw ApiException.unprocessable("invalid-name", "Give the Vietnamese name (1-200 characters)");
        }
        return n.strip();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
