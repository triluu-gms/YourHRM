package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CoreEvents.RoleAssignmentChanged;
import vn.yourhrm.core.internal.domain.Role;
import vn.yourhrm.core.internal.domain.RoleAssignment;
import vn.yourhrm.core.internal.domain.authz.ScopeRule;
import vn.yourhrm.core.internal.infra.ScopeRuleJson;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.core.internal.infra.MasterDataQueries;
import vn.yourhrm.core.internal.infra.RoleAssignmentRepository;
import vn.yourhrm.core.internal.infra.RoleRepository;
import vn.yourhrm.core.internal.infra.UserAccountRepository;
import vn.yourhrm.shared.auth.api.ScopeType;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Role assignments with data scope and validity (US-CORE-035). Scope ids are validated against Core master
 * data of the same tenant. Every change evicts the user's authorisation cache after commit.
 */
@Service
public class RoleAssignmentService {

    private final RoleAssignmentRepository assignments;
    private final RoleRepository roles;
    private final UserAccountRepository users;
    private final MasterDataQueries masterData;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;
    private final SodService sod;
    private final AuditWriter audit;

    public RoleAssignmentService(RoleAssignmentRepository assignments, RoleRepository roles,
            UserAccountRepository users, MasterDataQueries masterData, ApplicationEventPublisher events,
            BusinessClock clock, SodService sod, AuditWriter audit) {
        this.sod = sod;
        this.audit = audit;
        this.assignments = assignments;
        this.roles = roles;
        this.users = users;
        this.masterData = masterData;
        this.events = events;
        this.clock = clock;
    }

    public record AssignmentView(UUID id, UUID userId, UUID roleId, String roleCode, ScopeType scopeType,
            Set<UUID> scopeIds, boolean includeSubtree, LocalDate validFrom, LocalDate validTo, boolean activeToday,
            UUID grantedBy, Instant createdAt, UUID grantRequestId, List<SodService.Conflict> sodWarnings,
            ScopeRule scopeRule) {
    }

    /** @param scopeRule the rule of a CUSTOM_RULE scope (BR-CORE-032), else null */
    public record GrantCommand(UUID roleId, ScopeType scopeType, Set<UUID> scopeIds, Boolean includeSubtree,
            LocalDate validFrom, LocalDate validTo, ScopeRule scopeRule) {

        public GrantCommand(UUID roleId, ScopeType scopeType, Set<UUID> scopeIds, Boolean includeSubtree,
                LocalDate validFrom, LocalDate validTo) {
            this(roleId, scopeType, scopeIds, includeSubtree, validFrom, validTo, null);
        }
    }

    @Transactional(readOnly = true)
    public List<AssignmentView> list(UUID userId, boolean includeHistory) {
        UUID tenant = TenantContext.current().tenantId();
        requireUser(tenant, userId);
        LocalDate today = clock.today();
        return assignments.findByUser(tenant, userId).stream()
                .filter(a -> includeHistory || a.getValidTo() == null || a.getValidTo().isAfter(today))
                .map(a -> view(a, today))
                .toList();
    }

    /** A grant command checked against master data (shared with grant requests, BR-CORE-036). */
    record Validated(Role role, ScopeType scopeType, Set<UUID> scopeIds, LocalDate validFrom, LocalDate validTo,
            boolean includeSubtree, ScopeRule rule) {
    }

    /**
     * Direct grant (US-CORE-035), also used by system flows (tenant bootstrap). Users grant through
     * {@link RoleGrantService#grantOrRequest}, which sends a privileged role for approval when
     * {@code core.role_grant_approval_required} is on (BR-CORE-036). SoD BLOCK rules refuse the grant, WARN rules are
     * returned with it and audited (BR-CORE-037).
     */
    @Transactional
    public AssignmentView grant(UUID userId, GrantCommand cmd) {
        UUID tenant = TenantContext.current().tenantId();
        Validated v = validate(tenant, userId, cmd);
        return apply(tenant, userId, v, null);
    }

    /** Applies an approved grant request (BR-CORE-036): same checks, no approval gate. */
    @Transactional
    public AssignmentView applyApproved(UUID userId, GrantCommand cmd, UUID requestId) {
        UUID tenant = TenantContext.current().tenantId();
        return apply(tenant, userId, validate(tenant, userId, cmd), requestId);
    }

    private AssignmentView apply(UUID tenant, UUID userId, Validated v, UUID requestId) {
        TenantContext ctx = TenantContext.current();
        List<SodService.Conflict> warnings = sod.enforceGrant(userId, v.role().getId(), v.validFrom(), v.validTo());
        RoleAssignment a = (v.scopeType() == ScopeType.CUSTOM_RULE
                ? RoleAssignment.grantCustomRule(tenant, Ids.newId(), userId, v.role().getId(),
                        ScopeRuleJson.write(v.rule()), v.validFrom(), v.validTo(), ctx.userAccountId(), clock.now())
                : RoleAssignment.grant(tenant, Ids.newId(), userId, v.role().getId(), v.scopeType(), v.scopeIds(),
                        v.includeSubtree(), v.validFrom(), v.validTo(), ctx.userAccountId(), clock.now()))
                .fromGrantRequest(requestId);
        assignments.saveAndFlush(a);
        if (!warnings.isEmpty()) {
            audit.append(AuditWriter.Event.ofCurrentActor("SOD_WARNING", "core", "role_assignment",
                    a.getAssignmentId(), null, Map.of("userId", userId.toString(), "roleCode", v.role().getCode(),
                            "rules", String.join(",", warnings.stream().map(SodService.Conflict::ruleCode).toList())),
                    false));
        }
        events.publishEvent(new RoleAssignmentChanged(tenant, userId, a.getAssignmentId(), "GRANTED"));
        return view(a, clock.today(), v.role().getCode(), warnings);
    }

    /** Checks the user, the role (no derived role), the scope ids and the period. */
    Validated validate(UUID tenant, UUID userId, GrantCommand cmd) {
        requireUser(tenant, userId);
        Role role = roles.findByTenantIdAndId(tenant, cmd.roleId())
                .orElseThrow(() -> ApiException.unprocessable("unknown-role", "Role " + cmd.roleId() + " not found"));
        if (role.isSystem() && SystemRoleCodes.DERIVED.contains(role.getCode())) {
            // BR-CORE-033: LINE_MANAGER / ESS / FORMER_EMPLOYEE follow org and employment data; never granted by hand.
            throw ApiException.unprocessable("derived-role",
                    "Role " + role.getCode() + " is derived from organisation and employment data; it cannot be assigned");
        }
        Set<UUID> ids = cmd.scopeIds() == null ? Set.of() : new LinkedHashSet<>(cmd.scopeIds());
        if (cmd.scopeType().requiresIds() && ids.isEmpty()) {
            throw ApiException.unprocessable("scope-ids-required", "scopeIds are required for scope " + cmd.scopeType());
        }
        if (!cmd.scopeType().requiresIds() && !ids.isEmpty()) {
            throw ApiException.unprocessable("scope-ids-not-allowed", "scopeIds must be empty for scope " + cmd.scopeType());
        }
        if (cmd.scopeType().requiresIds()) {
            Set<UUID> missing = masterData.missingScopeIds(tenant, cmd.scopeType(), ids);
            if (!missing.isEmpty()) {
                throw ApiException.unprocessable("unknown-scope-ids",
                        "Unknown " + cmd.scopeType() + " id(s): " + missing, Map.of("scopeIds", List.copyOf(missing)));
            }
        }
        LocalDate validFrom = cmd.validFrom() == null ? clock.today() : cmd.validFrom();
        if (cmd.validTo() != null && !cmd.validTo().isAfter(validFrom)) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after validFrom (end is exclusive)");
        }
        boolean subtree = cmd.includeSubtree() == null || cmd.includeSubtree();
        ScopeRule rule = validateRule(tenant, cmd, validFrom);
        return new Validated(role, cmd.scopeType(), ids, validFrom, cmd.validTo(), subtree, rule);
    }

    /**
     * BR-CORE-032 (P2C Dev1): a CUSTOM_RULE scope needs a rule whose employee categories exist in the tenant and whose
     * grade structure exists; other scopes take none.
     */
    private ScopeRule validateRule(UUID tenant, GrantCommand cmd, LocalDate validFrom) {
        if (cmd.scopeType() != ScopeType.CUSTOM_RULE) {
            if (cmd.scopeRule() != null) {
                throw ApiException.unprocessable("scope-rule-not-allowed",
                        "A scope rule is only allowed for scope CUSTOM_RULE");
            }
            return null;
        }
        ScopeRule r = cmd.scopeRule();
        if (r == null) {
            throw ApiException.unprocessable("scope-rule-required",
                    "Scope CUSTOM_RULE needs employee categories and / or a grade range");
        }
        Set<String> missing = masterData.missingEmployeeCategories(tenant, r.employeeCategoryCodes());
        if (!missing.isEmpty()) {
            throw ApiException.unprocessable("unknown-employee-category",
                    "Unknown employee category code(s): " + missing, Map.of("codes", List.copyOf(missing)));
        }
        if (r.gradeStructureId() != null && !masterData.gradeStructureExists(tenant, r.gradeStructureId())) {
            throw ApiException.unprocessable("unknown-grade-structure",
                    "Grade structure " + r.gradeStructureId() + " not found");
        }
        return r;
    }

    /**
     * Revoke: an assignment that already took effect is closed at the start of today (exclusive end), so
     * the history stays; one that has not started yet is deleted.
     */
    @Transactional
    public void revoke(UUID userId, UUID assignmentId) {
        UUID tenant = TenantContext.current().tenantId();
        RoleAssignment a = assignments.findOne(tenant, assignmentId)
                .filter(x -> x.getUserId().equals(userId))
                .orElseThrow(() -> ApiException.notFound("Role assignment", assignmentId));
        LocalDate today = clock.today();
        if (a.startsOnOrAfter(today)) {
            assignments.delete(a);
        } else {
            a.endBefore(today);
            a.markEndProcessed(clock.now());
            assignments.save(a);
        }
        assignments.flush();
        events.publishEvent(new RoleAssignmentChanged(tenant, userId, assignmentId, "REVOKED"));
    }

    private void requireUser(UUID tenant, UUID userId) {
        if (users.findByTenantIdAndId(tenant, userId).isEmpty()) {
            throw ApiException.notFound("User", userId);
        }
    }

    private AssignmentView view(RoleAssignment a, LocalDate today) {
        String code = roles.findByTenantIdAndId(a.getTenantId(), a.getRoleId()).map(Role::getCode).orElse(null);
        return view(a, today, code, List.of());
    }

    private static AssignmentView view(RoleAssignment a, LocalDate today, String roleCode,
            List<SodService.Conflict> warnings) {
        return new AssignmentView(a.getAssignmentId(), a.getUserId(), a.getRoleId(), roleCode, a.getScopeType(),
                a.getScopeIds(), a.isIncludeSubtree(), a.getValidFrom(), a.getValidTo(), a.isActiveOn(today),
                a.getGrantedBy(), a.getCreatedAt(), a.getGrantRequestId(), warnings,
                ScopeRuleJson.read(a.getScopeRule()));
    }
}
