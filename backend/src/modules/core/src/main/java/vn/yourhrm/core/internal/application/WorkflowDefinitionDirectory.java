package vn.yourhrm.core.internal.application;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.WorkflowDefinitions;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * {@link WorkflowDefinitions}: the tenant's {@code core.workflow_definition} by code. Each read runs in its own
 * transaction, so a caller in another module's transaction still sees the tenant's rows.
 */
@Service
class WorkflowDefinitionDirectory implements WorkflowDefinitions {

    private final JdbcClient jdbc;
    private final BusinessClock clock;

    WorkflowDefinitionDirectory(JdbcClient jdbc, BusinessClock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Optional<Definition> find(String code) {
        if (code == null || code.isBlank()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        select d.id, d.code, d.process_type_code, d.status,
                               d.status = 'ACTIVE' and exists (
                                   select 1 from core.workflow_definition_version v
                                    where v.tenant_id = d.tenant_id and v.workflow_definition_id = d.id
                                      and v.status = 'PUBLISHED' and (v.valid_to is null or v.valid_to > :today))
                                 as usable
                          from core.workflow_definition d
                         where d.tenant_id = :t and d.code = :c""")
                .param("today", clock.today()).param("t", TenantContext.current().tenantId())
                .param("c", code.strip())
                .query((rs, n) -> new Definition(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("process_type_code"), rs.getString("status"), rs.getBoolean("usable")))
                .optional();
    }
}
