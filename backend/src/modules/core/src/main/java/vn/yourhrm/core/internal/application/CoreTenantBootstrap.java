package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.application.LegalEntityService.Attributes;
import vn.yourhrm.core.internal.application.RoleAssignmentService.GrantCommand;
import vn.yourhrm.core.internal.domain.LegalEntityStatus;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.saas.api.TenantBootstrap;
import vn.yourhrm.shared.auth.api.ScopeType;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's part of assisted provisioning (BR-SAAS-003, US-SAAS-004; SPI declared by SaaS): the first legal entity
 * (BR-CORE-001/002 rules and the plan's legal-entity limit apply), the reference data (company group profile, org
 * unit types, employee categories, system roles) and the Tenant Owner's account with the TENANT_OWNER role. Runs in the
 * new tenant's {@code TenantContext}; the discard methods are the saga's compensations.
 */
@Service
class CoreTenantBootstrap implements TenantBootstrap {

    private final LegalEntityService legalEntities;
    private final CompanyGroupService companyGroup;
    private final UserService users;
    private final RoleAssignmentService assignments;
    private final JdbcClient jdbc;

    CoreTenantBootstrap(LegalEntityService legalEntities, CompanyGroupService companyGroup, UserService users,
            RoleAssignmentService assignments, JdbcClient jdbc) {
        this.legalEntities = legalEntities;
        this.companyGroup = companyGroup;
        this.users = users;
        this.assignments = assignments;
        this.jdbc = jdbc;
    }

    @Override
    public UUID createFirstLegalEntity(FirstLegalEntity le) {
        Attributes a = new Attributes(le.legalNameVi(), le.legalNameEn(), null, le.taxCode(), null, null, null, null,
                null, null, le.adminUnitCode(), le.addressLine(), null, null, null, null, null, null, null, null, null, null);
        return legalEntities.create(le.code(), LegalEntityStatus.ACTIVE, le.validFrom(), a).id();
    }

    @Override
    @Transactional
    public void discardFirstLegalEntity(UUID legalEntityId) {
        UUID t = TenantContext.current().tenantId();
        jdbc.sql("delete from core.legal_entity_version where tenant_id = :t and legal_entity_id = :id")
                .param("t", t).param("id", legalEntityId).update();
        jdbc.sql("delete from core.legal_entity where tenant_id = :t and id = :id")
                .param("t", t).param("id", legalEntityId).update();
    }

    @Override
    public void seedReferenceData() {
        companyGroup.provision();
    }

    @Override
    @Transactional
    public UUID createOwnerAccount(OwnerAccount owner) {
        UUID t = TenantContext.current().tenantId();
        UUID role = jdbc.sql("select id from core.role where tenant_id = :t and code = :c and is_system")
                .param("t", t).param("c", SystemRoleCodes.TENANT_OWNER).query(UUID.class).optional()
                .orElseThrow(() -> new IllegalStateException("The TENANT_OWNER system role is not seeded"));
        UUID user = users.create(owner.login(), new UserService.Profile(owner.displayName(), owner.email(), null,
                owner.locale(), owner.identityId(), null, null, null)).id();
        assignments.grant(user, new GrantCommand(role, ScopeType.TENANT, Set.of(), true, LocalDate.of(2000, 1, 1),
                null));
        return user;
    }

    @Override
    @Transactional
    public void discardOwnerAccount(UUID userAccountId) {
        UUID t = TenantContext.current().tenantId();
        jdbc.sql("delete from core.role_assignment where tenant_id = :t and user_id = :id")
                .param("t", t).param("id", userAccountId).update();
        jdbc.sql("delete from core.user_account where tenant_id = :t and id = :id")
                .param("t", t).param("id", userAccountId).update();
    }
}
