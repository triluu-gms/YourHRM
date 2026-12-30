package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.ExportPart;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Outcome;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Core's DSR handler (BR-SAAS-081 / CO-07): user account data exported and anonymised; audit records never deleted. */
class CoreDsrIT extends IntegrationTest {

    @Autowired
    List<DataSubjectRequestHandler> handlers;

    private DataSubjectRequestHandler core() {
        return handlers.stream().filter(h -> h.module().equals("core")).findFirst().orElseThrow();
    }

    private static <T> T inTenant(UUID tenant, java.util.concurrent.Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "dsr", null, null), call);
    }

    @Test
    void exportsAndAnonymisesTheUserAccountButKeepsTheAuditTrail() throws Exception {
        UUID tenant = FIX.tenant("dsr-core");
        UUID le = FIX.legalEntity(tenant, "LE");
        UUID person = UUID.randomUUID();
        TestUser user = FIX.user(tenant, "nguyen.van.a@test.local");
        ADMIN.update("update core.user_account set person_id = ?, display_name = 'Nguyễn Văn A', email = ? where tenant_id = ? and id = ?",
                person, "nguyen.van.a@test.local", tenant, user.userId());
        UUID employment = UUID.randomUUID();
        ADMIN.update("""
                insert into core.user_employment (tenant_id, employment_id, user_account_id, person_id, legal_entity_id,
                       hire_type, hire_date, status)
                values (?, ?, ?, ?, ?, 'NEW', current_date - 400, 'ACTIVE')""", tenant, employment, user.userId(), person,
                le);
        ADMIN.update("""
                insert into core.notification (tenant_id, recipient_user_id, event_code, category, source_module, title, body)
                values (?, ?, 'core.ImportJobFinished', 'SYSTEM', 'core', 'Import xong', 'Lần import đã xong')""",
                tenant, user.userId());
        ADMIN.update("""
                insert into core.document (tenant_id, owner_module, owner_entity_type, subject_person_id,
                       document_type_code, title, retention_class, status)
                values (?, 'hr', 'hr.contract', ?, 'EVIDENCE', 'HĐLĐ', 'EMPLOYMENT_RECORD', 'ACTIVE')""", tenant, person);
        // an audit event the user caused (kept forever)
        ADMIN.update("""
                insert into audit.audit_event (tenant_id, actor_type, actor_id, action, object_schema, object_type, change)
                values (?, 'USER', ?, 'UPDATE', 'core', 'cost_centre', '{}')""", tenant, user.userId());
        DataSubjectRequestHandler handler = core();
        Request req = new Request(UUID.randomUUID(), "DSR-1", "PERSON", person);

        ExportPart export = inTenant(tenant, () -> handler.export(req));
        assertThat(export.status()).isEqualTo(DataSubjectRequestHandler.DONE);
        assertThat(export.data().get("core.user_account")).singleElement()
                .satisfies(r -> assertThat(r).containsEntry("login", "nguyen.van.a@test.local"));
        assertThat(export.data().get("core.notification")).hasSize(1);
        assertThat(export.data().get("core.document")).hasSize(1);
        assertThat(export.data().get("core.summary").getFirst()).containsEntry("auditEventsAsActor", 1L);

        // a live employment: refused
        Outcome refused = inTenant(tenant, () -> handler.erase(req));
        assertThat(refused.status()).isEqualTo(DataSubjectRequestHandler.REFUSED);

        ADMIN.update("update core.user_employment set status = 'ENDED', ended_at = now() where tenant_id = ? and employment_id = ?",
                tenant, employment);
        Outcome erased = inTenant(tenant, () -> handler.erase(req));
        assertThat(erased.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(erased.retained()).anyMatch(s -> s.startsWith("audit.audit_event"));
        Map<String, Object> account = ADMIN.queryForMap(
                "select login, display_name, email, identity_id, status from core.user_account where tenant_id = ? and id = ?",
                tenant, user.userId());
        assertThat((String) account.get("login")).startsWith("erased-");
        assertThat(account.get("display_name")).isNull();
        assertThat(account.get("email")).isNull();
        assertThat(account.get("identity_id")).isNull();
        assertThat(account.get("status")).isEqualTo("DEACTIVATED");
        assertThat(ADMIN.queryForObject("select count(*) from core.notification where tenant_id = ?", Integer.class,
                tenant)).isZero();
        // the audit trail stays, and the erasure did not copy the erased values into it
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and actor_id = ?",
                Integer.class, tenant, user.userId())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'user_account'
                   and change -> 'login' ->> 'new' like 'erased-%'""", Integer.class, tenant))
                .isZero();
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and action = 'DSR_ERASE'",
                Integer.class, tenant)).isEqualTo(1);
        // the document follows its retention class
        assertThat(ADMIN.queryForObject("select status from core.document where tenant_id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");

        // nobody else: not applicable
        Outcome none = inTenant(tenant, () -> handler.erase(new Request(UUID.randomUUID(), "DSR-2", "PERSON",
                UUID.randomUUID())));
        assertThat(none.status()).isEqualTo(DataSubjectRequestHandler.NOT_APPLICABLE);
    }
}
