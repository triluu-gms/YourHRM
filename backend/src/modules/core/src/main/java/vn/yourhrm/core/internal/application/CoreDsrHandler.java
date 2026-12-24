package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's handler of the SaaS DSR orchestration (BR-SAAS-081, CO-07; core-saas verification §6 item 2). Core keeps
 * little personal data of its own; per person (soft reference {@code person_id}):
 *
 * <table>
 *   <caption>What happens to Core's data on an erasure request</caption>
 *   <tr><th>Data</th><th>Access / portability</th><th>Erasure</th></tr>
 *   <tr><td>{@code core.user_account} (login, display name, work e-mail, mobile, locale, status)</td><td>exported</td>
 *       <td>anonymised (login {@code erased-<id>}, name / e-mail / mobile / identity link cleared, DEACTIVATED) once no
 *       employment of the person is ACTIVE; REFUSED while one is (the account is needed to work)</td></tr>
 *   <tr><td>{@code core.role_assignment} of those users</td><td>exported</td><td>kept (no personal data besides the
 *       pseudonymous user id; part of the access-control evidence)</td></tr>
 *   <tr><td>{@code core.notification} (+ deliveries) to those users</td><td>exported (last 500)</td><td>deleted</td></tr>
 *   <tr><td>{@code core.document} with {@code subject_person_id}</td><td>metadata exported (files via the owning
 *       module)</td><td>kept: each document follows its retention class and legal hold (BR-CORE-104); the retention
 *       scheduler purges it when due</td></tr>
 *   <tr><td>{@code core.workflow_*} requests and the action log</td><td>count only</td><td>kept: append-only approval
 *       evidence (BR-CORE-061), refers to the anonymised user id</td></tr>
 *   <tr><td>{@code audit.audit_event}</td><td>count only</td><td><b>never deleted</b> (BR-CORE-092, D9): kept for the
 *       audit retention of its category (BR-CORE-094); P2/P3 values stay masked in searches; it refers to the
 *       anonymised user id</td></tr>
 * </table>
 *
 * The anonymisation runs with {@code app.audit_mode = BATCH}, so the row audit does not copy the erased values into
 * the audit; one {@code DSR_ERASE} event without values records it instead. Runs with the request's tenant bound and
 * no user (the DPO's approval in SaaS is the authorisation).
 */
@Component
class CoreDsrHandler implements DataSubjectRequestHandler {

    private static final int NOTIFICATION_EXPORT_LIMIT = 500;

    private final JdbcClient jdbc;
    private final AuditWriter audit;
    private final TransactionTemplate tx;

    CoreDsrHandler(JdbcClient jdbc, AuditWriter audit, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
    }

    @Override
    public String module() {
        return "core";
    }

    @Override
    public Set<String> subjectTypes() {
        return Set.of(ConsentChecks.PERSON);
    }

    private List<UUID> users(UUID tenant, UUID person) {
        return jdbc.sql("""
                select id from core.user_account where tenant_id = :t and person_id = :p
                union
                select user_account_id from core.user_employment where tenant_id = :t and person_id = :p""")
                .param("t", tenant).param("p", person).query(UUID.class).list();
    }

    @Override
    public ExportPart export(Request request) {
        return tx.execute(s -> {
            UUID tenant = TenantContext.current().tenantId();
            List<UUID> users = users(tenant, request.subjectId());
            Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
            List<String> warnings = new ArrayList<>();
            if (users.isEmpty()) {
                data.put("core.user_account", List.of());
            } else {
                data.put("core.user_account", jdbc.sql("""
                        select id, login, display_name, email, mobile, locale, status, expires_at, access_revoked_at,
                               created_at
                          from core.user_account where tenant_id = :t and id in (:u) order by created_at""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.role_assignment", jdbc.sql("""
                        select ra.user_id as user_account_id, r.code as role_code, ra.scope_type, ra.valid_from, ra.valid_to
                          from core.role_assignment ra join core.role r on r.tenant_id = ra.tenant_id and r.id = ra.role_id
                         where ra.tenant_id = :t and ra.user_id in (:u) order by ra.valid_from""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                List<Map<String, Object>> notes = jdbc.sql("""
                        select created_at, event_code, title, body, read_at from core.notification
                         where tenant_id = :t and recipient_user_id in (:u) order by created_at desc limit :n""")
                        .param("t", tenant).param("u", users).param("n", NOTIFICATION_EXPORT_LIMIT + 1)
                        .query().listOfRows();
                if (notes.size() > NOTIFICATION_EXPORT_LIMIT) {
                    warnings.add("Only the latest " + NOTIFICATION_EXPORT_LIMIT + " notifications are included");
                    notes = notes.subList(0, NOTIFICATION_EXPORT_LIMIT);
                }
                data.put("core.notification", notes);
                Long workflow = jdbc.sql("""
                        select count(*) from core.workflow_instance where tenant_id = :t and requester_user_id in (:u)""")
                        .param("t", tenant).param("u", users).query(Long.class).single();
                Long auditEvents = jdbc.sql("""
                        select count(*) from audit.audit_event where tenant_id = :t and actor_id in (:u)""")
                        .param("t", tenant).param("u", users).query(Long.class).single();
                data.put("core.summary", List.of(Map.of("workflowRequests", workflow, "auditEventsAsActor",
                        auditEvents)));
            }
            data.put("core.document", jdbc.sql("""
                    select id, document_type_code, owner_entity_type, title, retention_class, legal_hold, status,
                           created_at
                      from core.document where tenant_id = :t and subject_person_id = :p and status <> 'PURGED'
                     order by created_at""")
                    .param("t", tenant).param("p", request.subjectId()).query().listOfRows());
            audit.append(AuditWriter.Event.ofCurrentActor("DSR_EXPORT", "core", "data_subject_request",
                    request.requestId(), null, Map.of("ref", String.valueOf(request.requestRef()),
                            "users", String.valueOf(users.size())), true));
            return new ExportPart(users.isEmpty() && data.get("core.document").isEmpty() ? NOT_APPLICABLE : DONE, data,
                    null, warnings, Instant.now());
        });
    }

    @Override
    public Outcome erase(Request request) {
        return tx.execute(s -> {
            UUID tenant = TenantContext.current().tenantId();
            UUID person = request.subjectId();
            List<UUID> users = users(tenant, person);
            long documents = jdbc.sql("""
                    select count(*) from core.document where tenant_id = :t and subject_person_id = :p
                       and status <> 'PURGED'""")
                    .param("t", tenant).param("p", person).query(Long.class).single();
            if (users.isEmpty() && documents == 0) {
                return new Outcome(NOT_APPLICABLE, null, null, List.of(), List.of(), null, Instant.now());
            }
            if (!users.isEmpty()) {
                // an employment link of the account without a user_employment row (P1 link on user_account) counts as
                // active while the account is in use: Core cannot see the employment status then, so it fails closed
                Long active = jdbc.sql("""
                        select (select count(*) from core.user_employment
                                 where tenant_id = :t and user_account_id in (:u) and status in ('ACTIVE', 'PREVIEW'))
                             + (select count(*) from core.user_account a
                                 where a.tenant_id = :t and a.id in (:u) and a.employment_id is not null
                                   and a.status in ('ACTIVE', 'INVITED', 'LOCKED')
                                   and not exists (select 1 from core.user_employment e
                                                    where e.tenant_id = a.tenant_id and e.user_account_id = a.id
                                                      and e.employment_id = a.employment_id))""")
                        .param("t", tenant).param("u", users).query(Long.class).single();
                if (active > 0) {
                    return new Outcome(REFUSED, null, null, List.of(), List.of(),
                            "The person has an active employment; the user account is needed until it ends",
                            Instant.now());
                }
            }
            List<String> cleared = new ArrayList<>();
            if (!users.isEmpty()) {
                // no row audit of the erased values (they would be copied into the audit trail)
                jdbc.sql("select set_config('app.audit_mode', 'BATCH', true)").query().singleValue();
                jdbc.sql("""
                        delete from core.notification_delivery
                         where tenant_id = :t and notification_id in
                               (select id from core.notification where tenant_id = :t and recipient_user_id in (:u))""")
                        .param("t", tenant).param("u", users).update();
                int notes = jdbc.sql("delete from core.notification where tenant_id = :t and recipient_user_id in (:u)")
                        .param("t", tenant).param("u", users).update();
                int accounts = jdbc.sql("""
                        update core.user_account
                           set login = 'erased-' || left(id::text, 8) || '-' || right(id::text, 4),
                               display_name = null, email = null, mobile = null, identity_id = null,
                               status = 'DEACTIVATED', access_revoked_at = coalesce(access_revoked_at, now()),
                               updated_at = now()
                         where tenant_id = :t and id in (:u)""")
                        .param("t", tenant).param("u", users).update();
                jdbc.sql("select set_config('app.audit_mode', '', true)").query().singleValue();
                cleared.add("core.user_account.login/display_name/email/mobile/identity_id (" + accounts + ")");
                cleared.add("core.notification (" + notes + ")");
            }
            List<String> retained = List.of(
                    "audit.audit_event: never deleted (BR-CORE-092); kept for the audit retention of its category (BR-CORE-094)",
                    "core.workflow_action_log / workflow_instance: append-only approval evidence (BR-CORE-061)",
                    "core.role_assignment: access-control evidence (pseudonymous user id)",
                    "core.document (" + documents + "): each follows its retention class and legal hold (BR-CORE-104)");
            audit.append(AuditWriter.Event.ofCurrentActor("DSR_ERASE", "core", "data_subject_request",
                    request.requestId(), null, Map.of("ref", String.valueOf(request.requestRef()),
                            "users", String.valueOf(users.size()), "documentsRetained", String.valueOf(documents)),
                    false));
            return new Outcome(RETAINED_LEGAL, "ANONYMISED_ACCOUNT", null, List.copyOf(cleared), retained,
                    "Audit trail, approval evidence and documents under retention are kept as the law requires",
                    Instant.now());
        });
    }

    static Instant instant(Object o) {
        return o instanceof OffsetDateTime odt ? odt.toInstant() : null;
    }
}
