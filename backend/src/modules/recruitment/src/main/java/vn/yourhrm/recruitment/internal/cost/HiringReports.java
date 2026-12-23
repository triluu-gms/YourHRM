package vn.yourhrm.recruitment.internal.cost;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.api.HiringStatistics;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Hiring reports of BRD 05 §8 for Dev4's scope, in the caller's data scope (requisition legal entity / org unit):
 * R-05 source effectiveness, R-06 cost, R-10 referral programme, R-11 diversity (aggregated, groups below
 * {@value #MIN_GROUP} suppressed), R-12 privacy compliance (DPO, tenant-wide) and R-13 quality of hire (by source or by
 * recruiter); plus P14 / P16
 * ({@link HiringStatistics}). Periods are {@code [from, to)} business dates (Asia/Ho_Chi_Minh).
 */
@Service
public class HiringReports implements HiringStatistics {

    static final int MIN_GROUP = 5;

    public record Report(String code, LocalDate from, LocalDate to, Map<String, Object> totals,
            List<Map<String, Object>> rows, List<String> notes) {
    }

    private final RecDb db;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final ObjectProvider<TenantUserDirectory> users;

    public HiringReports(RecDb db, AuthorizationService authz, BusinessClock clock,
            ObjectProvider<TenantUserDirectory> users) {
        this.db = db;
        this.authz = authz;
        this.clock = clock;
        this.users = users;
    }

    private static final String APP_JOIN = """
              from rec.application a
              join rec.job_opening o on o.tenant_id = a.tenant_id and o.id = a.job_opening_id
              join rec.requisition q on q.tenant_id = o.tenant_id and q.id = o.requisition_id
            """;

    /** R-05: applications, hires, probation pass %, cost and cost per hire by source channel. */
    @RecTransactional(readOnly = true)
    public Report sourceEffectiveness(LocalDate from, LocalDate to) {
        Scope s = scope(RecruitmentPermissions.HIRING_REPORT_VIEW);
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        period(s.bind(db.jdbc().sql("""
                        select a.source_channel as source,
                               count(*) filter (where a.applied_at >= :fts and a.applied_at < :tts) as applications,
                               count(*) filter (where a.hired_at >= :fts and a.hired_at < :tts) as hires,
                               count(h.id) filter (where a.hired_at >= :fts and a.hired_at < :tts
                                                     and h.probation_result = 'PASS') as probation_passed,
                               count(h.id) filter (where a.hired_at >= :fts and a.hired_at < :tts
                                                     and h.probation_result is not null) as probation_decided
                        """ + APP_JOIN + """
                          left join rec.hire_handoff h on h.tenant_id = a.tenant_id and h.application_id = a.id
                                and h.people_status = 'ACCEPTED'
                         where a.tenant_id = :t and """ + s.sql("q.legal_entity_id", "q.org_unit_id") + """
                         group by a.source_channel order by a.source_channel""")), from, to)
                .query().listOfRows().forEach(r -> rows.put((String) r.get("source"), new LinkedHashMap<>(r)));
        Map<String, BigDecimal> costs = new LinkedHashMap<>();
        period(s.bind(db.jdbc().sql("""
                        select coalesce(c.source_channel, p.channel, 'UNATTRIBUTED') as source, sum(c.amount) as cost
                          from rec.recruitment_cost c
                          left join rec.job_posting p on p.tenant_id = c.tenant_id and p.id = c.job_posting_id
                         where c.tenant_id = :t and c.status = 'ACTIVE' and c.incurred_on >= :f and c.incurred_on < :to
                           and """ + s.sql("c.legal_entity_id", "c.org_unit_id") + " group by 1")), from, to)
                .query().listOfRows().forEach(r -> costs.put((String) r.get("source"), (BigDecimal) r.get("cost")));
        costs.forEach((src, cost) -> rows.computeIfAbsent(src, k -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("source", k);
            m.put("applications", 0L);
            m.put("hires", 0L);
            m.put("probation_passed", 0L);
            m.put("probation_decided", 0L);
            return m;
        }));
        long hires = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> r : rows.values()) {
            BigDecimal cost = costs.getOrDefault((String) r.get("source"), BigDecimal.ZERO);
            long h = ((Number) r.get("hires")).longValue();
            long decided = ((Number) r.get("probation_decided")).longValue();
            r.put("cost", cost);
            r.put("cost_per_hire", h == 0 ? null : cost.divide(BigDecimal.valueOf(h), 0, RoundingMode.HALF_UP));
            r.put("probation_pass_pct", decided == 0 ? null : pct(((Number) r.get("probation_passed")).longValue(),
                    decided));
            hires += h;
            total = total.add(cost);
        }
        return new Report("R-05", from, to, totals("hires", hires, "cost", total, "cost_per_hire",
                hires == 0 ? null : total.divide(BigDecimal.valueOf(hires), 0, RoundingMode.HALF_UP)),
                List.copyOf(rows.values()), List.of());
    }

    /** R-06: cost by month, category and org unit; cost per hire. */
    @RecTransactional(readOnly = true)
    public Report cost(LocalDate from, LocalDate to) {
        Scope s = scope(RecruitmentPermissions.COST_VIEW);
        List<Map<String, Object>> rows = period(s.bind(db.jdbc().sql("""
                        select to_char(incurred_on, 'YYYY-MM') as month, category, org_unit_id,
                               sum(amount) as amount, count(*) as entries
                          from rec.recruitment_cost
                         where tenant_id = :t and status = 'ACTIVE' and incurred_on >= :f and incurred_on < :to
                           and """ + s.sql("legal_entity_id", "org_unit_id") + """
                         group by 1, 2, 3 order by 1, 2""")), from, to).query().listOfRows();
        BigDecimal total = rows.stream().map(r -> (BigDecimal) r.get("amount")).reduce(BigDecimal.ZERO,
                BigDecimal::add);
        long hires = hires(s, from, to);
        return new Report("R-06", from, to, totals("cost", total, "hires", hires, "cost_per_hire",
                hires == 0 ? null : total.divide(BigDecimal.valueOf(hires), 0, RoundingMode.HALF_UP)), rows,
                List.of("Budget comparison needs the staffing-plan cost budget (Dev1 slice, REC-INTEGRATE)"));
    }

    /** R-10: referrals, hires, bonuses due and paid by programme. */
    @RecTransactional(readOnly = true)
    public Report referrals(LocalDate from, LocalDate to) {
        Scope s = scope(RecruitmentPermissions.HIRING_REPORT_VIEW);
        List<Map<String, Object>> rows = period(s.bind(db.jdbc().sql("""
                        select coalesce(p.code, 'NO_PROGRAM') as program, count(*) as referrals,
                               count(*) filter (where r.status in ('HIRED','QUALIFIED','BONUS_INSTRUCTED','BONUS_PAID'))
                                   as hires,
                               coalesce(sum(r.bonus_amount) filter (where r.status in ('QUALIFIED','BONUS_INSTRUCTED')),
                                        0) as bonus_due,
                               coalesce(sum(r.bonus_amount) filter (where r.status = 'BONUS_PAID'), 0) as bonus_paid
                          from rec.referral r
                          join rec.job_opening o on o.tenant_id = r.tenant_id and o.id = r.job_opening_id
                          join rec.requisition q on q.tenant_id = o.tenant_id and q.id = o.requisition_id
                          left join rec.referral_program p on p.tenant_id = r.tenant_id and p.id = r.referral_program_id
                         where r.tenant_id = :t and r.submitted_at >= :fts and r.submitted_at < :tts
                           and """ + s.sql("q.legal_entity_id", "q.org_unit_id") + " group by 1 order by 1")), from,
                to).query().listOfRows();
        return new Report("R-10", from, to, Map.of(), rows, List.of());
    }

    /**
     * R-11: gender and age-band distribution through the funnel (applied, offered, hired); a group below
     * {@value #MIN_GROUP} is suppressed ({@code count = null, suppressed = true}) so nobody can be singled out.
     */
    @RecTransactional(readOnly = true)
    public Report diversity(LocalDate from, LocalDate to) {
        Scope s = scope(RecruitmentPermissions.HIRING_REPORT_VIEW);
        List<Map<String, Object>> raw = period(s.bind(db.jdbc().sql("""
                        with f as (
                          select coalesce(c.gender_code, 'UNSPECIFIED') as gender,
                                 case when c.birth_date is null then 'UNKNOWN'
                                      when age(a.applied_at::date, c.birth_date) < interval '25 years' then '<25'
                                      when age(a.applied_at::date, c.birth_date) < interval '35 years' then '25-34'
                                      when age(a.applied_at::date, c.birth_date) < interval '45 years' then '35-44'
                                      else '45+' end as age_band,
                                 a.status in ('OFFERED','READY_TO_HIRE','HIRED') as offered,
                                 a.status = 'HIRED' as hired
                        """ + APP_JOIN + """
                            join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                           where a.tenant_id = :t and a.applied_at >= :fts and a.applied_at < :tts
                             and c.status <> 'ANONYMISED' and """ + s.sql("q.legal_entity_id", "q.org_unit_id") + """
                        )
                        select stage, dimension, value, count(*) as n from (
                          select 'APPLIED' as stage, 'GENDER' as dimension, gender as value from f
                          union all select 'APPLIED', 'AGE_BAND', age_band from f
                          union all select 'OFFERED', 'GENDER', gender from f where offered
                          union all select 'OFFERED', 'AGE_BAND', age_band from f where offered
                          union all select 'HIRED', 'GENDER', gender from f where hired
                          union all select 'HIRED', 'AGE_BAND', age_band from f where hired
                        ) x group by 1, 2, 3 order by 1, 2, 3""")), from, to).query().listOfRows();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            long n = ((Number) r.get("n")).longValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("stage", r.get("stage"));
            m.put("dimension", r.get("dimension"));
            m.put("value", r.get("value"));
            m.put("count", n < MIN_GROUP ? null : n);
            m.put("suppressed", n < MIN_GROUP);
            rows.add(m);
        }
        return new Report("R-11", from, to, Map.of("min_group", MIN_GROUP), rows, List.of());
    }

    /** R-12 (DPO, tenant-wide): consents by purpose, expiring consents, legal holds, deletions executed. */
    @RecTransactional(readOnly = true)
    public Report privacy(LocalDate from, LocalDate to) {
        if (!authz.can(RecruitmentPermissions.PRIVACY_VIEW, AuthorizationTarget.tenant())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "The privacy report needs rec.privacy.view for the whole tenant");
        }
        List<Map<String, Object>> rows = db.jdbc().sql("""
                        select purpose_code, cached_status, count(*) as n,
                               count(*) filter (where expires_at > now() and expires_at <= now() + interval '30 days')
                                   as expiring_30d
                          from rec.candidate_consent_ref where tenant_id = :t group by 1, 2 order by 1, 2""")
                .param("t", tenant()).query().listOfRows();
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("legal_holds_active", db.jdbc().sql("""
                        select count(*) from rec.candidate_legal_hold where tenant_id = :t and released_at is null""")
                .param("t", tenant()).query(Long.class).single());
        totals.put("candidates_anonymised", period(db.jdbc().sql("""
                        select count(*) from rec.candidate where tenant_id = :t and status = 'ANONYMISED'
                           and anonymised_at >= :fts and anonymised_at < :tts"""), from, to).query(Long.class).single());
        totals.put("candidates_due_for_deletion", db.jdbc().sql("""
                        select count(*) from rec.candidate where tenant_id = :t and status <> 'ANONYMISED'
                           and retention_until < :d""").param("t", tenant()).param("d", clock.today())
                .query(Long.class).single());
        return new Report("R-12", from, to, totals, rows,
                List.of("DSR register and SLA: SaaS privacy centre (saas.data_subject_request)"));
    }

    /** R-13 dimensions (D-rec-int-07): by source channel (default) or by recruiter. */
    public static final java.util.Set<String> QUALITY_DIMENSIONS = java.util.Set.of("source", "recruiter");

    /** R-13 by source channel (signature kept for callers of round 1, e.g. a report-provider registration). */
    @RecTransactional(readOnly = true)
    public Report qualityOfHire(LocalDate from, LocalDate to) {
        return qualityOfHire(from, to, "source");
    }

    /**
     * R-13: probation pass rate and 6 / 12-month retention of hires by source channel or by recruiter
     * (D-rec-int-07). A recruiter is a user with role {@code RECRUITER} in the opening's {@code hiring_team}, or in
     * the requisition's team when the opening names no recruiter; a hire with several recruiters counts for each of
     * them, a hire with none falls in the row {@code recruiter_id = null}. R-13 has no minimum group size (R-11 only).
     */
    @RecTransactional(readOnly = true)
    public Report qualityOfHire(LocalDate from, LocalDate to, String dimension) {
        String dim = dimension == null || dimension.isBlank() ? "source" : dimension.strip().toLowerCase();
        if (!QUALITY_DIMENSIONS.contains(dim)) {
            throw ApiException.unprocessable("invalid-dimension", "R-13 dimension is source or recruiter");
        }
        boolean byRecruiter = "recruiter".equals(dim);
        Scope s = scope(RecruitmentPermissions.HIRING_REPORT_VIEW);
        LocalDate today = clock.today();
        String key = byRecruiter ? "r.recruiter_id" : "a.source_channel";
        String recruiterJoin = !byRecruiter ? "" : """
                          left join lateral (
                                select distinct m ->> 'user_account_id' as recruiter_id
                                  from jsonb_array_elements(case when exists (
                                           select 1 from jsonb_array_elements(o.hiring_team) e
                                            where e ->> 'role' = 'RECRUITER') then o.hiring_team
                                       else q.hiring_team end) m
                                 where m ->> 'role' = 'RECRUITER' and m ->> 'user_account_id' is not null) r on true
                """;
        List<Map<String, Object>> rows = new ArrayList<>(period(s.bind(db.jdbc().sql("select " + key + " as "
                + (byRecruiter ? "recruiter_id" : "source") + """
                               , count(*) as hires,
                               count(*) filter (where h.probation_result = 'PASS') as probation_passed,
                               count(*) filter (where h.probation_result = 'FAIL') as probation_failed,
                               count(*) filter (where h.started_on <= :d6) as eligible_6m,
                               count(*) filter (where h.started_on <= :d6 and (h.terminated_on is null
                                                     or h.terminated_on > h.started_on + interval '6 months'))
                                   as retained_6m,
                               count(*) filter (where h.started_on <= :d12) as eligible_12m,
                               count(*) filter (where h.started_on <= :d12 and (h.terminated_on is null
                                                     or h.terminated_on > h.started_on + interval '12 months'))
                                   as retained_12m
                        """ + APP_JOIN + """
                          join rec.hire_handoff h on h.tenant_id = a.tenant_id and h.application_id = a.id
                               and h.people_status = 'ACCEPTED'
                        """ + recruiterJoin + """
                         where a.tenant_id = :t and a.hired_at >= :fts and a.hired_at < :tts
                           and """ + s.sql("q.legal_entity_id", "q.org_unit_id") + """
                         group by 1 order by 1 nulls last""")), from, to)
                .param("d6", today.minusMonths(6)).param("d12", today.minusMonths(12)).query().listOfRows());
        Map<String, String> names = byRecruiter ? recruiterNames(rows) : Map.of();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> r = rows.get(i);
            if (byRecruiter) {
                String id = (String) r.get("recruiter_id");
                m.put("recruiter_id", id);
                m.put("recruiter_name", id == null ? null : names.getOrDefault(id, id));
            }
            m.putAll(r);
            long passed = n(m, "probation_passed");
            long decided = passed + n(m, "probation_failed");
            m.put("probation_pass_pct", decided == 0 ? null : pct(passed, decided));
            m.put("retention_6m_pct", n(m, "eligible_6m") == 0 ? null : pct(n(m, "retained_6m"), n(m, "eligible_6m")));
            m.put("retention_12m_pct", n(m, "eligible_12m") == 0 ? null
                    : pct(n(m, "retained_12m"), n(m, "eligible_12m")));
            rows.set(i, m);
        }
        return new Report("R-13", from, to, Map.of("dimension", dim), rows, byRecruiter
                ? List.of("A hire with several recruiters counts for each of them; recruiter_id = null: no recruiter "
                        + "in the opening's or the requisition's hiring team")
                : List.of());
    }

    /** Display names of the recruiters (Core user directory); an id that is not a known user keeps the raw value. */
    private Map<String, String> recruiterNames(List<Map<String, Object>> rows) {
        TenantUserDirectory dir = users.getIfAvailable();
        java.util.Set<UUID> ids = new java.util.HashSet<>();
        for (Map<String, Object> r : rows) {
            String id = (String) r.get("recruiter_id");
            if (id != null) {
                try {
                    ids.add(UUID.fromString(id));
                } catch (IllegalArgumentException e) {
                    // free-text id stored before the role catalogue validation (Dev1): shown as stored
                }
            }
        }
        Map<String, String> out = new java.util.HashMap<>();
        if (dir != null && !ids.isEmpty()) {
            dir.findAll(tenant(), ids).forEach(u -> out.put(u.userAccountId().toString(),
                    u.displayName() != null ? u.displayName() : u.login()));
        }
        return out;
    }

    // ------------------------------------------------------------------ P14 / P16

    @Override
    @RecTransactional(readOnly = true)
    public List<HireCount> hires(LocalDate from, LocalDate to) {
        Scope s = TenantContext.current().userAccountId() == null ? new Scope(ScopePredicate.tenant())
                : scope(RecruitmentPermissions.HIRING_REPORT_VIEW);
        return period(s.bind(db.jdbc().sql("""
                        select to_char(a.hired_at at time zone 'Asia/Ho_Chi_Minh', 'YYYY-MM'), q.legal_entity_id,
                               c.gender_code, c.nationality_code, f.contract_type_code, count(*)
                        """ + APP_JOIN + """
                          join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                          left join rec.offer f on f.tenant_id = a.tenant_id and f.application_id = a.id
                               and f.status = 'ACCEPTED'
                         where a.tenant_id = :t and a.status = 'HIRED' and a.hired_at >= :fts and a.hired_at < :tts
                           and """ + s.sql("q.legal_entity_id", "q.org_unit_id") + """
                         group by 1, 2, 3, 4, 5 order by 1, 2""")), from, to)
                .query((rs, n) -> new HireCount(rs.getString(1), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getLong(6))).list();
    }

    @Override
    @RecTransactional(readOnly = true)
    public Usage usage() {
        return db.jdbc().sql("""
                        select (select count(*) from rec.job_opening where tenant_id = :t and status = 'OPEN'),
                               (select count(*) from rec.job_posting where tenant_id = :t and status = 'PUBLISHED'),
                               (select count(*) from rec.candidate where tenant_id = :t and status <> 'ANONYMISED'),
                               (select count(*) from rec.candidate_file where tenant_id = :t
                                   and parse_status in ('PARSED','CONFIRMED','FAILED'))""")
                .param("t", tenant())
                .query((rs, n) -> new Usage(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).single();
    }

    // ------------------------------------------------------------------ internals

    private long hires(Scope s, LocalDate from, LocalDate to) {
        return period(s.bind(db.jdbc().sql("select count(*) " + APP_JOIN + """
                         where a.tenant_id = :t and a.hired_at >= :fts and a.hired_at < :tts
                           and """ + s.sql("q.legal_entity_id", "q.org_unit_id"))), from, to).query(Long.class)
                .single();
    }

    private Scope scope(String permission) {
        ScopePredicate p = authz.scopeFor(permission, clock.today());
        if (p.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope", "Nothing is in your data scope");
        }
        return new Scope(p);
    }

    private static org.springframework.jdbc.core.simple.JdbcClient.StatementSpec period(
            org.springframework.jdbc.core.simple.JdbcClient.StatementSpec spec, LocalDate from, LocalDate to) {
        return spec.param("t", tenant()).param("f", from).param("to", to)
                .param("fts", Timestamp.from(from.atStartOfDay(BusinessClock.VIETNAM).toInstant()))
                .param("tts", Timestamp.from(to.atStartOfDay(BusinessClock.VIETNAM).toInstant()));
    }

    private static Map<String, Object> totals(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static long n(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).longValue();
    }

    private static BigDecimal pct(long part, long whole) {
        return BigDecimal.valueOf(part * 100L).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
