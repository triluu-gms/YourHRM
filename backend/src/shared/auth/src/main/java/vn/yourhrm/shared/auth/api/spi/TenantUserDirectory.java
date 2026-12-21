package vn.yourhrm.shared.auth.api.spi;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The tenant's user accounts as the identity side (SaaS, ADR-0005 "SaaS authenticates, Core authorises") needs them:
 * login, work e-mail, status, linked Keycloak identity and the codes of the roles the user holds today. Implemented by
 * Core ({@code core.user_account}, {@code core.role_assignment}); SaaS declares it here because SaaS may not depend on
 * Core. Every method runs in its own Core transaction under the tenant context bound by the caller (a request or a
 * bus delivery), so RLS confines it to {@code tenantId}.
 */
public interface TenantUserDirectory {

    /**
     * @param status    {@code core.user_account.status}: INVITED, ACTIVE, FORMER_EMPLOYEE, DEACTIVATED, LOCKED
     * @param email     the work e-mail on file (pii:P1), null when the user has none
     * @param roleCodes codes of the roles assigned and valid today (derived ESS / FORMER_EMPLOYEE not included)
     * @param employeeCode the {@code employee_no} of the employment linked to the account (SSO match by employee
     *                     code, D-dev3-16); null without an employment or while Core does not provide it yet
     */
    record DirectoryUser(UUID userAccountId, String login, String displayName, String email, String status,
            UUID identityId, UUID personId, UUID employmentId, String locale, Set<String> roleCodes,
            String employeeCode) {

        public DirectoryUser {
            roleCodes = roleCodes == null ? Set.of() : Set.copyOf(roleCodes);
        }

        /** Without the employee code (directories that do not provide it yet). */
        public DirectoryUser(UUID userAccountId, String login, String displayName, String email, String status,
                UUID identityId, UUID personId, UUID employmentId, String locale, Set<String> roleCodes) {
            this(userAccountId, login, displayName, email, status, identityId, personId, employmentId, locale,
                    roleCodes, null);
        }
    }

    Optional<DirectoryUser> find(UUID tenantId, UUID userAccountId);

    /** The users of {@code userAccountIds} that exist (unknown ids are left out). */
    List<DirectoryUser> findAll(UUID tenantId, Collection<UUID> userAccountIds);

    /** Every user of the tenant that is linked to an identity (any status). */
    List<DirectoryUser> withIdentity(UUID tenantId);

    /**
     * Codes of the tenant's privileged roles, whose holders must use MFA (BR-SAAS-039, US-SAAS-024): Tenant Owner,
     * Tenant Admin and every role that carries a privileged, step-up, sensitive-view, admin or payroll-approval
     * permission. Core decides; SaaS only enforces.
     */
    Set<String> mfaRequiredRoleCodes(UUID tenantId);

    /** A role of the tenant's catalogue as a picker shows it. */
    record RoleOption(String code, String nameVi, String nameEn) {
    }

    /**
     * The tenant's roles (code and names) for pickers such as the dashboard audience (BR-SAAS-050, D-dev4-16 (c)).
     * Empty by default until Core implements it; callers then fall back to the role codes users hold today.
     */
    default List<RoleOption> roleCatalogue(UUID tenantId) {
        return List.of();
    }

    /** Links the user account to the Keycloak identity SaaS created for it (US-SAAS-028 ESS activation). */
    void linkIdentity(UUID tenantId, UUID userAccountId, UUID identityId);
}
