package vn.yourhrm.people.internal.application.documents;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.PersonRetentionPurged;
import vn.yourhrm.people.api.PrivacyRequests.AnonymisationConfirmation;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.application.privacy.RetentionAnonymiser;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Retention purge of former employees (BR-PPL-154, Dev2 ppl-p2). For every person without a live employment:
 * <ul>
 *   <li>RESTRICTED once {@code hr.retention.optional_data_months} months have passed since the last employment ended
 *       (0 = off): contact, emergency contacts, optional statuses and unused bank accounts are cleared, the statutory
 *       labour / SI / tax records stay;</li>
 *   <li>FULL once the legal period {@code privacy.retention.labour_records_years} after the last employment end is
 *       over: the identity is anonymised and the subject key destroyed.</li>
 * </ul>
 * Both run through the privacy stream ({@code PrivacyService.anonymise}); an ACTIVE legal hold on the whole person
 * holds the purge back. Each purge is appended to the verifiable purge chain and published as
 * {@code people.PersonRetentionPurged} for the other modules. PPL-INTEGRATE: SaaS retention scheduler (BR-SAAS) —
 * once it drives the categories, {@link #runDue} becomes its callback; until then People's daily job runs it.
 */
@Service
public class RetentionPurgeService {

    public static final String SETTING_OPTIONAL_MONTHS = "hr.retention.optional_data_months";

    public record Candidate(UUID personId, String employeeNos, LocalDate lastEmploymentEnd, String stage,
            LocalDate dueOn, boolean held) {
    }

    public record RunResult(String runRef, int restricted, int full, int heldBack, List<UUID> persons) {
    }

    private final HrDb db;
    private final PersonSupport support;
    private final AuthorizationService authz;
    private final Settings settings;
    private final EmployeeDocumentService repository;
    private final RetentionAnonymiser anonymiser;
    private final HrOutbox outbox;
    private final AuditLog audit;

    public RetentionPurgeService(HrDb db, PersonSupport support, AuthorizationService authz, Settings settings,
            EmployeeDocumentService repository, RetentionAnonymiser anonymiser, HrOutbox outbox, AuditLog audit) {
        this.db = db;
        this.support = support;
        this.authz = authz;
        this.settings = settings;
        this.repository = repository;
        this.anonymiser = anonymiser;
        this.outbox = outbox;
        this.audit = audit;
    }

    /** Who the purge would process on {@code today} (review screen). */
    @HrTransactional(readOnly = true)
    public List<Candidate> candidates(LocalDate today) {
        requireOperator();
        return due(today);
    }

    /** Runs the purge now as the retention operator. */
    @HrTransactional
    public RunResult run(LocalDate today) {
        requireOperator();
        return runDue(today, "manual:" + Ids.newId());
    }

    /** The scheduled purge (job step; no user check). */
    @HrTransactional
    public RunResult runDue(LocalDate today, String runRef) {
        int restricted = 0;
        int full = 0;
        int held = 0;
        List<UUID> persons = new ArrayList<>();
        for (Candidate c : due(today)) {
            if (c.held()) {
                held++;
                continue;
            }
            AnonymisationConfirmation done = anonymiser.anonymise(c.personId(), runRef);
            boolean isFull = "FULL".equals(done.mode());
            repository.appendLog("PERSON", c.personId(), null, null, null, c.dueOn(),
                    isFull ? "ANONYMISED_FULL" : "ANONYMISED_RESTRICTED", runRef);
            outbox.publish(new PersonRetentionPurged(support.tenant(), c.personId(), done.mode(),
                    c.lastEmploymentEnd(), done.retainedUntil(), today));
            if (isFull) {
                full++;
            } else {
                restricted++;
            }
            persons.add(c.personId());
        }
        if (!persons.isEmpty() || held > 0) {
            audit.record(new BusinessAction("RETENTION_PURGE", "hr", "person", null, null, Map.of("runRef", runRef,
                    "restricted", String.valueOf(restricted), "full", String.valueOf(full), "held",
                    String.valueOf(held))));
        }
        return new RunResult(runRef, restricted, full, held, persons);
    }

    private List<Candidate> due(LocalDate today) {
        Integer floor = repository.floor();
        int years = floor == null ? 10_000 : floor; // no legal value: never FULL
        long months = settings.longValue(SETTING_OPTIONAL_MONTHS, Settings.Scope.tenant(), today);
        return db.jdbc().sql("""
                        with former as (
                          select p.id, string_agg(e.employee_no, ', ' order by e.hire_date) as nos,
                                 max(coalesce(e.end_date, e.hire_date)) as last_end
                            from hr.person p
                            join hr.employment e on e.tenant_id = p.tenant_id and e.person_id = p.id
                                                and e.status <> 'CANCELLED'
                           where p.tenant_id = :t
                             and not exists (select 1 from hr.employment x where x.tenant_id = p.tenant_id
                                                and x.person_id = p.id and x.status in ('PRE_HIRE','ACTIVE','SUSPENDED'))
                           group by p.id),
                        done as (
                          select person_id, bool_or(outcome = 'ANONYMISED_FULL') as full_done,
                                 bool_or(outcome = 'ANONYMISED_RESTRICTED') as restricted_done
                            from hr.employee_document_purge_log where tenant_id = :t and target = 'PERSON'
                           group by person_id)
                        select f.id, f.nos, f.last_end,
                               case when cast(f.last_end + make_interval(years => :y) as date) < :d then 'FULL'
                                    else 'RESTRICTED' end as stage,
                               case when cast(f.last_end + make_interval(years => :y) as date) < :d
                                    then cast(f.last_end + make_interval(years => :y) as date)
                                    else cast(f.last_end + make_interval(months => :m) as date) end as due_on,
                               exists (select 1 from hr.employee_document_hold h where h.tenant_id = :t
                                          and h.person_id = f.id and h.status = 'ACTIVE' and h.category_code is null)
                                 as held
                          from former f left join done d on d.person_id = f.id
                         where (cast(f.last_end + make_interval(years => :y) as date) < :d
                                 and not coalesce(d.full_done, false))
                            or (:m > 0 and cast(f.last_end + make_interval(months => :m) as date) < :d
                                 and not coalesce(d.restricted_done, false) and not coalesce(d.full_done, false))
                         order by f.last_end, f.id""")
                .param("t", support.tenant()).param("y", years).param("m", (int) months).param("d", today)
                .query((rs, n) -> new Candidate(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getBoolean(6)))
                .list();
    }

    private void requireOperator() {
        if (!authz.hasTenantWidePermission(PeoplePermissions.RETENTION_EXECUTE)) {
            throw DocumentKeys.forbidden("The retention purge needs a tenant-wide " + PeoplePermissions.RETENTION_EXECUTE);
        }
    }
}
