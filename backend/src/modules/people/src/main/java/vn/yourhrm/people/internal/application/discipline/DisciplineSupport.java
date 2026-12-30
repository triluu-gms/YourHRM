package vn.yourhrm.people.internal.application.discipline;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.PeopleLegalParameters;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules.Params;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/** Shared plumbing of the discipline, suspension, liability and reward services (Dev3 ppl-p2). */
@Component
public class DisciplineSupport {

    /** The employment facts the services need. */
    public record Emp(UUID id, UUID personId, UUID legalEntityId, String employeeNo, String status) {
    }

    private final HrDb db;
    private final PeopleLegalParameters legal;
    private final WorkflowService workflow;

    public DisciplineSupport(HrDb db, PeopleLegalParameters legal, WorkflowService workflow) {
        this.db = db;
        this.legal = legal;
        this.workflow = workflow;
    }

    public Emp employment(UUID employmentId) {
        return db.jdbc().sql("""
                        select id, person_id, legal_entity_id, employee_no, status from hr.employment
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", employmentId)
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    /** The discipline legal parameter; 422 {@code legal-parameter-missing} when the pack lacks it. */
    public Params params(UUID legalEntityId, LocalDate on) {
        try {
            return legal.find(DisciplineRules.LEGAL_KEY, new Scope(legalEntityId, null), on)
                    .map(v -> DisciplineRules.parse(v.asMap()))
                    .orElseThrow(() -> new IllegalStateException("not published"));
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("legal-parameter-missing", "Legal parameter "
                    + DisciplineRules.LEGAL_KEY + " is unusable: " + e.getMessage(),
                    Map.of("key", DisciplineRules.LEGAL_KEY));
        }
    }

    /** Optional legal parameter (e.g. the damage deduction cap); empty when not published. */
    public Optional<Object> optionalParam(String key, UUID legalEntityId, LocalDate on) {
        try {
            return legal.find(key, new Scope(legalEntityId, null), on).map(v -> v.value());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Starts the Core approval of a record about an employee. */
    public void startApproval(String process, String subjectType, UUID subjectId, int version, Emp e,
            Map<String, Object> summary, Map<String, Object> conditions, LocalDate asOf) {
        Optional<UUID[]> org = db.jdbc().sql("select pa.org_unit_id, pa.location_id from"
                        + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", e.id()).param("asOf", asOf)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        ApprovalSubjects.ofEmployment(db, summary, e.id());
        workflow.start(new StartRequest(process, subjectType, subjectId, version, process + ":" + subjectId + ":"
                + version, null, e.personId(), e.legalEntityId(), org.map(o -> o[0]).orElse(null),
                org.map(o -> o[1]).orElse(null), null, summary, conditions, Map.of()));
    }

    /** One page of a tenant-wide list (P2C Dev8, gap 1). */
    public record Page<T>(List<T> items, long total, int page, int size) {
    }

    /**
     * Filter of the tenant-wide lists of work suspensions and material liabilities: status, employee (employment, legal
     * entity, or {@code q} = employee number prefix / part of the name), a date range on the record's main date, paging.
     */
    public record ListFilter(String status, UUID employmentId, UUID legalEntityId, String q, LocalDate from,
            LocalDate to, Integer page, Integer size) {
    }

    static final int MAX_PAGE_SIZE = 200;

    /**
     * The ids of the rows of {@code table} (with {@code employment_id}, {@code status} and {@code dateColumn}) whose
     * employee lies in the caller's scope of {@code permission}, newest first. {@code table} and {@code dateColumn} are
     * code constants, never user input.
     */
    Page<UUID> scopedPage(String table, String dateColumn, String permission, Set<String> statuses, ListFilter f,
            EmployeeAccess access, LocalDate today) {
        int size = f.size() == null ? 50 : f.size();
        int page = f.page() == null ? 0 : f.page();
        if (size < 1 || size > MAX_PAGE_SIZE || page < 0) {
            throw ApiException.unprocessable("invalid-page", "size must be 1.." + MAX_PAGE_SIZE + " and page >= 0");
        }
        String status = f.status() == null || f.status().isBlank() ? null : f.status().strip().toUpperCase(Locale.ROOT);
        if (status != null && !statuses.contains(status)) {
            throw ApiException.unprocessable("invalid-status", "Status must be one of " + statuses);
        }
        String q = f.q() == null || f.q().isBlank() ? null : f.q().strip();
        SqlFragment scope = access.scope(permission, today, "sc");
        List<Long> total = new ArrayList<>();
        List<UUID> ids = db.jdbc().sql("select r.id, count(*) over () as total from "
                        + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id"
                        + " join " + table + " r on r.tenant_id = e.tenant_id and r.employment_id = e.id"
                        + " where e.tenant_id = :t and (" + scope.sql() + ")"
                        + " and (cast(:st as text) is null or r.status = :st)"
                        + " and (cast(:emp as uuid) is null or e.id = :emp)"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le)"
                        + " and (cast(:q as text) is null or p.full_name_search like '%' || sys.search_key(:q) || '%'"
                        + "      or e.employee_no ilike :q || '%')"
                        + " and (cast(:from as date) is null or r." + dateColumn + " >= :from)"
                        + " and (cast(:to as date) is null or r." + dateColumn + " <= :to)"
                        + " order by r." + dateColumn + " desc, r.id desc limit :size offset :off")
                .param("t", tenant()).param("asOf", today).param("st", status).param("emp", f.employmentId())
                .param("le", f.legalEntityId()).param("q", q).param("from", f.from()).param("to", f.to())
                .param("size", size).param("off", (long) page * size).params(scope.params())
                .query((rs, n) -> {
                    if (total.isEmpty()) {
                        total.add(rs.getLong("total"));
                    }
                    return rs.getObject(1, UUID.class);
                }).list();
        return new Page<>(ids, total.isEmpty() ? 0 : total.getFirst(), page, size);
    }

    public static void checkVersion(int actual, Integer expected) {
        if (expected == null || actual != expected) {
            throw ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
        }
    }

    public static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
