package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.core.internal.infra.EnvelopeCipher;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's handler of the SaaS DSR orchestration (BR-SAAS-081, CO-07; core-saas verification §6 item 2). Core keeps
 * little personal data of its own; it finds a person through the soft references {@code person_id}, the person's
 * employments known to Core ({@code core.user_employment}) and the person's user accounts. Every table of {@code core}
 * / {@code audit} with personal data and what happens to it is listed in {@link CoreDsrCoverage} (checked against the
 * schema by {@code CoreDsrCoverageIT}). In short:
 *
 * <ul>
 * <li><b>Access / portability</b>: user accounts, employment links, role assignments (incl. CUSTOM_RULE scopes) and
 * grant requests, approval delegations, notifications (last 500) and notification preferences, workflow requests by
 * or about the person and the actions the person took (last 500), custom field values of the person / their
 * employments (P3 values decrypted, the subject's own), document metadata with version / malware-scan data,
 * reorganisation mappings and owned cost centres; counts of approval tasks, staged import rows and audit events.</li>
 * <li><b>Erasure</b>: REFUSED while an employment of the person's user is active (the account is needed to work).
 * Otherwise the user accounts are anonymised (login {@code erased-<id>}, name / e-mail / mobile / identity link
 * cleared, DEACTIVATED), notifications with their deliveries and notification preferences deleted, unused one-click
 * approval links revoked, the name snapshot of decided reorganisation mappings cleared. The rest is kept
 * RETAINED_LEGAL until the latest end of: the audit retention (security / general, BR-CORE-094, legal floors from the
 * Legal Parameter Service) counted from the last audit or workflow activity, each document's retention due date
 * (BR-CORE-104) and the purge date of import jobs that staged the person. A legal hold, an unresolved floor or an
 * undated document leaves the end unknown (null) and says why. Custom field values follow their owner record (People's
 * erasure destroys the person's subject key, which crypto-shreds the P3 values).</li>
 * </ul>
 *
 * The anonymisation runs with {@code app.audit_mode = BATCH}, so the row audit does not copy the erased values into
 * the audit; one {@code DSR_ERASE} event without values records it instead ({@code DSR_EXPORT} for an export). Runs
 * with the request's tenant bound and no user (the DPO's approval in SaaS is the authorisation). Rectification
 * (RECTIFY) is MANUAL in the SaaS orchestration: the data is corrected in the owning screens.
 */
@Component
class CoreDsrHandler implements DataSubjectRequestHandler {

    private static final int EXPORT_LIMIT = 500;
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final JdbcClient jdbc;
    private final AuditWriter audit;
    private final TransactionTemplate tx;
    private final EnvelopeCipher cipher;
    private final AuditRetentionService auditRetention;
    private final BusinessClock clock;

    CoreDsrHandler(JdbcClient jdbc, AuditWriter audit, PlatformTransactionManager txManager, EnvelopeCipher cipher,
            AuditRetentionService auditRetention, BusinessClock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.tx = new TransactionTemplate(txManager);
        this.cipher = cipher;
        this.auditRetention = auditRetention;
        this.clock = clock;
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

    /** The person's employments Core knows (user links, P1 account link). */
    private List<UUID> employments(UUID tenant, UUID person, List<UUID> users) {
        List<UUID> out = new ArrayList<>(jdbc.sql("""
                select employment_id from core.user_employment where tenant_id = :t and person_id = :p""")
                .param("t", tenant).param("p", person).query(UUID.class).list());
        if (!users.isEmpty()) {
            jdbc.sql("""
                    select employment_id from core.user_account
                     where tenant_id = :t and id in (:u) and employment_id is not null""")
                    .param("t", tenant).param("u", users).query(UUID.class).list().stream()
                    .filter(e -> !out.contains(e)).forEach(out::add);
        }
        return out;
    }

    /** Record ids that stand for the person in other tables (the person and their employments). */
    private static List<UUID> targets(UUID person, List<UUID> employments) {
        List<UUID> out = new ArrayList<>();
        out.add(person);
        out.addAll(employments);
        return out;
    }

    private List<Map<String, Object>> limited(String section, List<Map<String, Object>> rows, List<String> warnings) {
        if (rows.size() > EXPORT_LIMIT) {
            warnings.add("Only the latest " + EXPORT_LIMIT + " rows of " + section + " are included");
            return rows.subList(0, EXPORT_LIMIT);
        }
        return rows;
    }

    // ================================================================================================== export

    @Override
    public ExportPart export(Request request) {
        return tx.execute(s -> {
            UUID tenant = TenantContext.current().tenantId();
            UUID person = request.subjectId();
            List<UUID> users = users(tenant, person);
            List<UUID> employments = employments(tenant, person, users);
            List<UUID> targets = targets(person, employments);
            Map<String, List<Map<String, Object>>> data = new LinkedHashMap<>();
            List<String> warnings = new ArrayList<>();
            boolean any = !users.isEmpty();
            if (users.isEmpty()) {
                data.put("core.user_account", List.of());
            } else {
                data.put("core.user_account", jdbc.sql("""
                        select id, login, display_name, email, mobile, locale, status, expires_at, access_revoked_at,
                               created_at
                          from core.user_account where tenant_id = :t and id in (:u) order by created_at""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.user_employment", jdbc.sql("""
                        select user_account_id, employment_id, legal_entity_id, hire_type, hire_date, status,
                               termination_date, ended_at
                          from core.user_employment where tenant_id = :t and user_account_id in (:u)
                         order by hire_date""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.role_assignment", jdbc.sql("""
                        select ra.user_id as user_account_id, r.code as role_code, ra.scope_type, ra.scope_ids::text as scope_ids,
                               ra.scope_rule::text as scope_rule, ra.include_subtree, ra.valid_from, ra.valid_to
                          from core.role_assignment ra join core.role r on r.tenant_id = ra.tenant_id and r.id = ra.role_id
                         where ra.tenant_id = :t and ra.user_id in (:u) order by ra.valid_from""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.role_grant_request", jdbc.sql("""
                        select g.user_id as user_account_id, r.code as role_code, g.scope_type, g.valid_from, g.valid_to,
                               g.reason, g.status, g.decision_note, g.created_at, g.decided_at
                          from core.role_grant_request g join core.role r on r.tenant_id = g.tenant_id and r.id = g.role_id
                         where g.tenant_id = :t and g.user_id in (:u) order by g.created_at""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.approval_delegation", jdbc.sql("""
                        select id, delegator_user_id, delegate_user_id, process_type_codes::text as process_type_codes,
                               valid_from, valid_to
                          from core.approval_delegation
                         where tenant_id = :t and (delegator_user_id in (:u) or delegate_user_id in (:u))
                         order by valid_from""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.notification", limited("core.notification", jdbc.sql("""
                        select created_at, event_code, title, body, read_at from core.notification
                         where tenant_id = :t and recipient_user_id in (:u) order by created_at desc limit :n""")
                        .param("t", tenant).param("u", users).param("n", EXPORT_LIMIT + 1)
                        .query().listOfRows(), warnings));
                data.put("core.notification_preference", jdbc.sql("""
                        select category, channels::text as channels, digest::text as digest from core.notification_preference
                         where tenant_id = :t and user_id in (:u) order by category""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.notification_user_setting", jdbc.sql("""
                        select quiet_from::text as quiet_from, quiet_to::text as quiet_to, digest_time::text as digest_time,
                               fallback_channel from core.notification_user_setting
                         where tenant_id = :t and user_id in (:u)""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.workflow_action_log", limited("core.workflow_action_log", jdbc.sql("""
                        select workflow_instance_id, occurred_at, action, from_status, to_status, comment, channel,
                               host(client_ip) as client_ip
                          from core.workflow_action_log
                         where tenant_id = :t and (actor_user_id in (:u) or on_behalf_of_user_id in (:u))
                         order by occurred_at desc limit :n""")
                        .param("t", tenant).param("u", users).param("n", EXPORT_LIMIT + 1)
                        .query().listOfRows(), warnings));
                data.put("core.cost_centre", jdbc.sql("""
                        select code, name, valid_from, valid_to from core.cost_centre
                         where tenant_id = :t and owner_user_id in (:u) order by code""")
                        .param("t", tenant).param("u", users).query().listOfRows());
                data.put("core.org_unit_version", jdbc.sql("""
                        select org_unit_id, name_vi, valid_from, valid_to from core.org_unit_version
                         where tenant_id = :t and manager_user_id in (:u) order by valid_from""")
                        .param("t", tenant).param("u", users).query().listOfRows());
            }
            data.put("core.workflow_instance", limited("core.workflow_instance", jdbc.sql("""
                    select id, process_type_code, status, outcome, request_summary::text as request_summary, submitted_at,
                           completed_at
                      from core.workflow_instance
                     where tenant_id = :t and (subject_person_id = :p
                           or requester_user_id = any(cast(:u as uuid[])) or on_behalf_of_user_id = any(cast(:u as uuid[])))
                     order by created_at desc limit :n""")
                    .param("t", tenant).param("p", person).param("u", ids(users)).param("n", EXPORT_LIMIT + 1)
                    .query().listOfRows(), warnings));
            data.put("core.custom_field_value", customFields(tenant, person, targets, warnings));
            data.put("core.document", jdbc.sql("""
                    select id, document_type_code, owner_module, owner_entity_type, title, retention_class,
                           retention_due_at, legal_hold, status, created_at
                      from core.document where tenant_id = :t and subject_person_id = :p and status <> 'PURGED'
                     order by created_at""")
                    .param("t", tenant).param("p", person).query().listOfRows());
            data.put("core.document_version", jdbc.sql("""
                    select v.document_id, v.version_no, v.file_name, v.content_type, v.size_bytes, v.source,
                           v.scan_status, v.scanned_at, v.created_at
                      from core.document_version v
                      join core.document d on d.tenant_id = v.tenant_id and d.id = v.document_id
                     where v.tenant_id = :t and d.subject_person_id = :p and d.status <> 'PURGED'
                     order by v.document_id, v.version_no""")
                    .param("t", tenant).param("p", person).query().listOfRows());
            data.put("core.reorg_mapping", employments.isEmpty() ? List.of() : jdbc.sql("""
                    select reorg_package_id, employment_id, employee_no, employee_name, from_org_unit_id,
                           to_org_unit_id, to_position_id, status, applied_at
                      from core.reorg_mapping where tenant_id = :t and employment_id in (:e) order by created_at""")
                    .param("t", tenant).param("e", employments).query().listOfRows());
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("workflowTasksAssigned", users.isEmpty() ? 0L : jdbc.sql("""
                    select count(*) from core.workflow_task
                     where tenant_id = :t and (assignee_user_id in (:u) or acted_by_user_id in (:u)
                           or original_assignee_user_id in (:u))""")
                    .param("t", tenant).param("u", users).query(Long.class).single());
            summary.put("importRowsAboutSubject", jdbc.sql("""
                    select count(*) from core.import_row where tenant_id = :t and target_id in (:r)""")
                    .param("t", tenant).param("r", targets).query(Long.class).single());
            summary.put("auditEventsAsActor", users.isEmpty() ? 0L : jdbc.sql("""
                    select count(*) from audit.audit_event where tenant_id = :t and actor_id in (:u)""")
                    .param("t", tenant).param("u", users).query(Long.class).single());
            summary.put("auditEventsAboutSubject", jdbc.sql("""
                    select count(*) from audit.audit_event where tenant_id = :t and object_id in (:r)""")
                    .param("t", tenant).param("r", targets).query(Long.class).single());
            data.put("core.summary", List.of(summary));
            for (Map.Entry<String, List<Map<String, Object>>> e : data.entrySet()) {
                if (!e.getKey().equals("core.summary") && !e.getValue().isEmpty()) {
                    any = true;
                }
            }
            any |= summary.values().stream().anyMatch(v -> ((Long) v) > 0);
            Map<String, String> counts = new LinkedHashMap<>();
            counts.put("ref", String.valueOf(request.requestRef()));
            counts.put("users", String.valueOf(users.size()));
            data.forEach((k, v) -> counts.put(k, String.valueOf(v.size())));
            audit.append(AuditWriter.Event.ofCurrentActor("DSR_EXPORT", "core", "data_subject_request",
                    request.requestId(), null, counts, true));
            return new ExportPart(any ? DONE : NOT_APPLICABLE, data, null, warnings, Instant.now());
        });
    }

    private static String[] ids(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toArray(String[]::new);
    }

    /** Custom field values on the person's records; P3 values opened with the person's key (the subject's own). */
    private List<Map<String, Object>> customFields(UUID tenant, UUID person, List<UUID> targets,
            List<String> warnings) {
        record Row(UUID defId, String schema, String table, UUID target, String code, String label, String piiClass,
                Object plain, byte[] enc) {
        }
        List<Row> rows = jdbc.sql("""
                select v.custom_field_def_id, v.target_schema, v.target_table, v.target_id, d.field_code, d.label_vi,
                       d.pii_class, coalesce(v.value_text, v.value_num::text, v.value_date::text, v.value_bool::text,
                                             v.value_code) as plain, v.value_enc
                  from core.custom_field_value v
                  join core.custom_field_def d on d.tenant_id = v.tenant_id and d.id = v.custom_field_def_id
                 where v.tenant_id = :t and v.target_id in (:r)
                 order by v.target_schema, v.target_table, d.sort_order, d.field_code""")
                .param("t", tenant).param("r", targets)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getBytes(9)))
                .list();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("record", r.schema() + "." + r.table());
            m.put("recordId", r.target());
            m.put("field", r.code());
            m.put("label", r.label());
            m.put("piiClass", r.piiClass());
            Object value = r.plain();
            if (r.enc() != null) {
                try {
                    value = cipher.open(tenant, new EnvelopeCipher.Subject(ConsentChecks.PERSON, person),
                            "core.custom_field_value:" + r.defId() + ":" + r.target(), r.enc());
                } catch (EnvelopeCipher.SubjectShreddedException e) {
                    value = null;
                    warnings.add("custom field " + r.code() + ": value crypto-shredded (subject key destroyed)");
                } catch (RuntimeException e) {
                    value = null;
                    warnings.add("custom field " + r.code() + ": value could not be decrypted");
                }
            }
            m.put("value", value);
            out.add(m);
        }
        return out;
    }

    // =================================================================================================== erase

    @Override
    public Outcome erase(Request request) {
        return tx.execute(s -> {
            UUID tenant = TenantContext.current().tenantId();
            UUID person = request.subjectId();
            List<UUID> users = users(tenant, person);
            List<UUID> employments = employments(tenant, person, users);
            List<UUID> targets = targets(person, employments);
            long documents = jdbc.sql("""
                    select count(*) from core.document where tenant_id = :t and subject_person_id = :p
                       and status <> 'PURGED'""")
                    .param("t", tenant).param("p", person).query(Long.class).single();
            long workflows = jdbc.sql("""
                    select count(*) from core.workflow_instance where tenant_id = :t and subject_person_id = :p""")
                    .param("t", tenant).param("p", person).query(Long.class).single();
            long customFields = jdbc.sql("""
                    select count(*) from core.custom_field_value where tenant_id = :t and target_id in (:r)""")
                    .param("t", tenant).param("r", targets).query(Long.class).single();
            long importRows = jdbc.sql("select count(*) from core.import_row where tenant_id = :t and target_id in (:r)")
                    .param("t", tenant).param("r", targets).query(Long.class).single();
            if (users.isEmpty() && documents == 0 && workflows == 0 && customFields == 0 && importRows == 0
                    && employments.isEmpty()) {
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
                    audit.append(AuditWriter.Event.ofCurrentActor("DSR_ERASE_REFUSED", "core",
                            "data_subject_request", request.requestId(), null,
                            Map.of("ref", String.valueOf(request.requestRef()), "reason", "employment-active"),
                            false));
                    return new Outcome(REFUSED, null, null, List.of(), List.of(),
                            "The person has an active employment; the user account is needed until it ends",
                            Instant.now());
                }
            }
            List<String> cleared = new ArrayList<>();
            // no row audit of the erased values (they would be copied into the audit trail)
            jdbc.sql("select set_config('app.audit_mode', 'BATCH', true)").query().singleValue();
            if (!users.isEmpty()) {
                jdbc.sql("""
                        delete from core.notification_delivery
                         where tenant_id = :t and notification_id in
                               (select id from core.notification where tenant_id = :t and recipient_user_id in (:u))""")
                        .param("t", tenant).param("u", users).update();
                int notes = jdbc.sql("delete from core.notification where tenant_id = :t and recipient_user_id in (:u)")
                        .param("t", tenant).param("u", users).update();
                int prefs = jdbc.sql("delete from core.notification_preference where tenant_id = :t and user_id in (:u)")
                        .param("t", tenant).param("u", users).update();
                int settings = jdbc.sql("""
                        delete from core.notification_user_setting where tenant_id = :t and user_id in (:u)""")
                        .param("t", tenant).param("u", users).update();
                int links = jdbc.sql("""
                        update core.workflow_action_link set revoked_at = now(), updated_at = now()
                         where tenant_id = :t and recipient_user_id in (:u) and revoked_at is null and used_at is null""")
                        .param("t", tenant).param("u", users).update();
                int accounts = jdbc.sql("""
                        update core.user_account
                           set login = 'erased-' || left(id::text, 8) || '-' || right(id::text, 4),
                               display_name = null, email = null, mobile = null, identity_id = null,
                               status = 'DEACTIVATED', access_revoked_at = coalesce(access_revoked_at, now()),
                               updated_at = now()
                         where tenant_id = :t and id in (:u)""")
                        .param("t", tenant).param("u", users).update();
                cleared.add("core.user_account.login/display_name/email/mobile/identity_id (" + accounts + ")");
                cleared.add("core.notification (" + notes + ")");
                cleared.add("core.notification_preference (" + prefs + ")");
                cleared.add("core.notification_user_setting (" + settings + ")");
                cleared.add("core.workflow_action_link revoked (" + links + ")");
            }
            if (!employments.isEmpty()) {
                int mappings = jdbc.sql("""
                        update core.reorg_mapping set employee_name = null, employee_no = null, updated_at = now()
                         where tenant_id = :t and employment_id in (:e) and status <> 'PROPOSED'
                           and (employee_name is not null or employee_no is not null)""")
                        .param("t", tenant).param("e", employments).update();
                cleared.add("core.reorg_mapping.employee_name/employee_no (" + mappings + ")");
            }
            jdbc.sql("select set_config('app.audit_mode', '', true)").query().singleValue();

            Retention retention = retention(tenant, person, users, targets);
            List<String> retained = new ArrayList<>();
            retained.add("audit.audit_event: never deleted (BR-CORE-092); kept for the audit retention of its category"
                    + " (BR-CORE-094)");
            retained.add("core.workflow_instance / workflow_task / workflow_action_log (" + workflows
                    + " about the person): append-only approval evidence (BR-CORE-061)");
            retained.add("core.role_assignment / role_grant_request / approval_delegation / user_employment:"
                    + " access-control evidence (pseudonymous user id)");
            retained.add("core.document (" + documents + "): each follows its retention class and legal hold"
                    + " (BR-CORE-104)");
            retained.add("core.import_row (" + importRows + "): import evidence until the job's purge date");
            retained.add("core.custom_field_value (" + customFields + "): follows the owner record; P3 values are"
                    + " crypto-shredded with the person's subject key");
            Map<String, String> details = new LinkedHashMap<>();
            details.put("ref", String.valueOf(request.requestRef()));
            details.put("users", String.valueOf(users.size()));
            details.put("documentsRetained", String.valueOf(documents));
            details.put("retainedUntil", String.valueOf(retention.until()));
            audit.append(AuditWriter.Event.ofCurrentActor("DSR_ERASE", "core", "data_subject_request",
                    request.requestId(), null, details, false));
            String reason = "Audit trail, approval evidence and documents under retention are kept as the law requires"
                    + (retention.unknown().isEmpty() ? "" : "; end unknown: " + String.join("; ", retention.unknown()));
            return new Outcome(RETAINED_LEGAL, users.isEmpty() ? "RETAINED_RECORDS" : "ANONYMISED_ACCOUNT",
                    retention.until(), List.copyOf(cleared), List.copyOf(retained), reason, Instant.now());
        });
    }

    /** End of the legal retention of what Core keeps, null with the reasons when some end is not known. */
    record Retention(LocalDate until, List<String> unknown) {
    }

    Retention retention(UUID tenant, UUID person, List<UUID> users, List<UUID> targets) {
        List<String> unknown = new ArrayList<>();
        LocalDate until = null;
        // audit and approval evidence: last activity + the longest audit retention in force (security / general)
        Optional<LocalDate> lastActivity = lastActivity(tenant, person, users, targets);
        if (lastActivity.isPresent()) {
            Integer years = null;
            for (AuditRetentionService.Policy p : auditRetention.policies()) {
                if (!Set.of("SECURITY", "GENERAL").contains(p.category())) {
                    continue;
                }
                if (p.effectiveYears() == null) {
                    unknown.add("audit retention floor " + p.floorKey() + " not defined");
                    years = null;
                    break;
                }
                years = years == null ? p.effectiveYears() : Math.max(years, p.effectiveYears());
            }
            if (years != null) {
                until = max(until, lastActivity.get().plusYears(years));
            }
        }
        // documents: their own retention due date; a legal hold or an undated document leaves the end open
        Map<String, Object> docs = jdbc.sql("""
                select count(*) filter (where legal_hold) as held,
                       count(*) filter (where not legal_hold and retention_due_at is null) as undated,
                       max(retention_due_at) as due
                  from core.document where tenant_id = :t and subject_person_id = :p and status <> 'PURGED'""")
                .param("t", tenant).param("p", person).query().singleRow();
        if (((Number) docs.get("held")).longValue() > 0) {
            unknown.add("a document of the person is under legal hold");
        }
        if (((Number) docs.get("undated")).longValue() > 0) {
            unknown.add("a document of the person has no retention due date yet");
        }
        until = max(until, date(docs.get("due")));
        // import evidence: the purge date of the jobs that staged the person
        Map<String, Object> imports = jdbc.sql("""
                select count(*) filter (where j.purge_due_at is null) as undated, max(j.purge_due_at) as due
                  from core.import_row r join core.import_job j on j.tenant_id = r.tenant_id and j.id = r.import_job_id
                 where r.tenant_id = :t and r.target_id in (:r)""")
                .param("t", tenant).param("r", targets).query().singleRow();
        if (((Number) imports.get("undated")).longValue() > 0) {
            unknown.add("an import job that staged the person has no purge date");
        }
        until = max(until, date(imports.get("due")));
        return new Retention(unknown.isEmpty() ? until : null, unknown);
    }

    private Optional<LocalDate> lastActivity(UUID tenant, UUID person, List<UUID> users, List<UUID> targets) {
        List<UUID> all = new ArrayList<>(targets);
        all.addAll(users);
        OffsetDateTime last = jdbc.sql("""
                select max(at) from (
                  select max(occurred_at) as at from audit.audit_event
                   where tenant_id = :t and (actor_id in (:a) or object_id in (:a))
                  union all
                  select max(coalesce(completed_at, updated_at)) from core.workflow_instance
                   where tenant_id = :t and (subject_person_id = :p or requester_user_id in (:a))) x""")
                .param("t", tenant).param("a", all).param("p", person)
                .query((rs, n) -> rs.getObject(1, OffsetDateTime.class)).list().stream().filter(java.util.Objects::nonNull)
                .findFirst().orElse(null);
        LocalDate today = clock.today();
        return Optional.ofNullable(last).map(t -> t.atZoneSameInstant(VN).toLocalDate())
                .map(d -> d.isAfter(today) ? today : d);
    }

    private static LocalDate date(Object o) {
        if (o instanceof OffsetDateTime odt) {
            return odt.atZoneSameInstant(VN).toLocalDate();
        }
        if (o instanceof java.sql.Timestamp ts) {
            return ts.toInstant().atZone(VN).toLocalDate();
        }
        if (o instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        return o instanceof LocalDate ld ? ld : null;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a == null ? b : b == null ? a : (b.isAfter(a) ? b : a);
    }

    static Instant instant(Object o) {
        return o instanceof OffsetDateTime odt ? odt.toInstant() : null;
    }
}
