package vn.yourhrm.recruitment.internal.offer;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Selection reports, limited to the requisitions whose org unit the caller's {@code rec.selection_report.view} covers.
 *
 * <ul>
 *   <li>R-07 offer analytics: offers sent in the period by status, decline reasons, compa-ratio distribution,
 *       out-of-band share, GROSS vs NET share; the acceptance rate per application (D-rec-dev3-17): each
 *       application's last offer version with an outcome in the period, (ACCEPTED + RENEGED) / (ACCEPTED + RENEGED +
 *       DECLINED + EXPIRED), and the reneged rate RENEGED / (ACCEPTED + RENEGED). Aggregates only: no candidate and no
 *       amount.</li>
 *   <li>R-08 interviewer activity: per panelist, interviews held in the period, scorecards submitted, on time
 *       (by {@code scorecard_due_at}), late, still missing; scorecard SLA compliance.</li>
 * </ul>
 */
@Service
public class SelectionReportService {

    private static final ZoneId VN = BusinessClock.VIETNAM;
    /** Compa-ratio buckets: [lower, upper) with labels. */
    static final List<BigDecimal> BUCKETS = List.of(new BigDecimal("0.8"), new BigDecimal("0.9"), BigDecimal.ONE,
            new BigDecimal("1.1"), new BigDecimal("1.2"));

    /**
     * @param sent                   offer versions sent in the period ({@code byStatus}: their current status)
     * @param applicationsDecided    applications whose last offer outcome in the period is ACCEPTED, RENEGED,
     *                               DECLINED or EXPIRED (D-rec-dev3-17)
     * @param applicationsAccepted   of those, ACCEPTED or RENEGED (a reneged offer was accepted)
     * @param applicationsReneged    of those, RENEGED
     * @param acceptanceRate         accepted / decided applications
     * @param renegedRate            reneged / accepted applications
     * @param outcomesByApplication  the applications by the outcome counted
     */
    public record OfferAnalytics(LocalDate from, LocalDate to, int sent, Map<String, Integer> byStatus,
            int applicationsDecided, int applicationsAccepted, int applicationsReneged, BigDecimal acceptanceRate,
            BigDecimal renegedRate, Map<String, Integer> outcomesByApplication, Map<String, Integer> declineReasons,
            Map<String, Integer> compaRatio, int outOfBand, BigDecimal outOfBandShare, int gross, int net,
            BigDecimal netShare) {
    }

    public record InterviewerRow(UUID userAccountId, String name, int interviews, int submitted, int onTime,
            int late, int missing, BigDecimal slaCompliance) {
    }

    public record InterviewerActivity(LocalDate from, LocalDate to, int interviews, int scorecardsExpected,
            int onTime, BigDecimal slaCompliance, List<InterviewerRow> interviewers) {
    }

    private final RecDb db;
    private final AuthorizationService authz;
    private final ObjectProvider<TenantUserDirectory> users;
    private final BusinessClock clock;

    SelectionReportService(RecDb db, AuthorizationService authz, ObjectProvider<TenantUserDirectory> users,
            BusinessClock clock) {
        this.db = db;
        this.authz = authz;
        this.users = users;
        this.clock = clock;
    }

    @RecTransactional(readOnly = true)
    public OfferAnalytics offers(LocalDate from, LocalDate to) {
        LocalDate[] p = period(from, to);
        record O(UUID orgUnit, String status, String basis, boolean oob, BigDecimal compa, String reason) {
        }
        List<O> rows = db.jdbc().sql("""
                        select org_unit_id, status, salary_basis, is_out_of_band, compa_ratio, decline_reason_code
                          from rec.offer where tenant_id = :t and sent_at >= :f and sent_at < :e""")
                .param("t", SelectionContexts.tenant()).param("f", start(p[0])).param("e", start(p[1].plusDays(1)))
                .query((rs, n) -> new O(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getBoolean(4), rs.getBigDecimal(5), rs.getString(6)))
                .list();
        Scope scope = new Scope();
        rows = rows.stream().filter(o -> scope.covers(o.orgUnit())).toList();
        Map<String, Integer> byStatus = new TreeMap<>();
        Map<String, Integer> reasons = new TreeMap<>();
        Map<String, Integer> compa = new LinkedHashMap<>();
        for (String label : bucketLabels()) {
            compa.put(label, 0);
        }
        int oob = 0;
        int net = 0;
        for (O o : rows) {
            byStatus.merge(o.status(), 1, Integer::sum);
            if (o.reason() != null && "DECLINED".equals(o.status())) {
                reasons.merge(o.reason(), 1, Integer::sum);
            }
            if (o.compa() != null) {
                compa.merge(bucket(o.compa()), 1, Integer::sum);
            }
            oob += o.oob() ? 1 : 0;
            net += "NET".equals(o.basis()) ? 1 : 0;
        }
        Map<String, Integer> outcomes = outcomesByApplication(p, scope);
        int accepted = outcomes.getOrDefault("ACCEPTED", 0);
        int reneged = outcomes.getOrDefault("RENEGED", 0);
        int taken = accepted + reneged;
        int decided = taken + outcomes.getOrDefault("DECLINED", 0) + outcomes.getOrDefault("EXPIRED", 0);
        return new OfferAnalytics(p[0], p[1], rows.size(), byStatus, decided, taken, reneged, rate(taken, decided),
                rate(reneged, taken), outcomes, reasons, compa, oob, rate(oob, rows.size()), rows.size() - net, net,
                rate(net, rows.size()));
    }

    /**
     * D-rec-dev3-17: per application, the last offer version (highest {@code offer_version}) whose outcome fell in the
     * period, counted by that outcome. Outcomes are ACCEPTED, RENEGED, DECLINED (on the answer's local date) and
     * EXPIRED (on the day after the inclusive answer-by date); SUPERSEDED and CHANGE_REQUESTED versions are
     * negotiation steps, not outcomes, and are never counted. A RENEGED offer counts on the local date it was reneged
     * ({@code reneged_at}, D-rec-r2-dev3-01); offers reneged before that column existed fall back to the answer date.
     */
    private Map<String, Integer> outcomesByApplication(LocalDate[] p, Scope scope) {
        record A(UUID orgUnit, String status) {
        }
        List<A> last = db.jdbc().sql("""
                        select org_unit_id, status from (
                            select distinct on (application_id) application_id, org_unit_id, status
                              from (select application_id, org_unit_id, status, offer_version,
                                           case when status = 'EXPIRED' then expires_on + 1
                                                when status = 'RENEGED'
                                                     then (coalesce(reneged_at, responded_at, updated_at)
                                                           at time zone :tz)::date
                                                else (coalesce(responded_at, updated_at) at time zone :tz)::date
                                           end as outcome_on
                                      from rec.offer
                                     where tenant_id = :t
                                       and status in ('ACCEPTED', 'RENEGED', 'DECLINED', 'EXPIRED')) o
                             where outcome_on between :f and :to
                             order by application_id, offer_version desc) x""")
                .param("tz", VN.getId()).param("t", SelectionContexts.tenant()).param("f", p[0]).param("to", p[1])
                .query((rs, n) -> new A(rs.getObject(1, UUID.class), rs.getString(2))).list();
        Map<String, Integer> out = new TreeMap<>();
        last.stream().filter(a -> scope.covers(a.orgUnit())).forEach(a -> out.merge(a.status(), 1, Integer::sum));
        return out;
    }

    @RecTransactional(readOnly = true)
    public InterviewerActivity interviewers(LocalDate from, LocalDate to) {
        LocalDate[] p = period(from, to);
        Instant now = clock.now();
        record P(UUID orgUnit, UUID interview, UUID user, String role, Instant due, String scStatus,
                Instant submittedAt) {
        }
        List<P> rows = db.jdbc().sql("""
                        select r.org_unit_id, i.id, ip.user_account_id, ip.panel_role, i.scorecard_due_at, s.status,
                               s.submitted_at
                          from rec.interview i
                          join rec.interview_panel ip on ip.tenant_id = i.tenant_id and ip.interview_id = i.id
                          left join rec.scorecard s on s.tenant_id = ip.tenant_id and s.interview_panel_id = ip.id
                          join rec.application a on a.tenant_id = i.tenant_id and a.id = i.application_id
                          join rec.job_opening j on j.tenant_id = a.tenant_id and j.id = a.job_opening_id
                          join rec.requisition r on r.tenant_id = j.tenant_id and r.id = j.requisition_id
                         where i.tenant_id = :t and i.status in ('SCHEDULED', 'COMPLETED')
                           and i.scheduled_end_at < :now and i.scheduled_start_at >= :f and i.scheduled_start_at < :e""")
                .param("t", SelectionContexts.tenant()).param("now", java.sql.Timestamp.from(now))
                .param("f", start(p[0])).param("e", start(p[1].plusDays(1)))
                .query((rs, n) -> new P(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), ts(rs.getTimestamp(5)), rs.getString(6),
                        ts(rs.getTimestamp(7))))
                .list();
        Scope scope = new Scope();
        rows = rows.stream().filter(r -> scope.covers(r.orgUnit())).toList();
        Map<UUID, int[]> per = new HashMap<>();   // interviews, submitted, onTime, late, missing
        Set<UUID> interviews = new java.util.HashSet<>();
        for (P r : rows) {
            interviews.add(r.interview());
            int[] c = per.computeIfAbsent(r.user(), u -> new int[5]);
            c[0]++;
            if ("OBSERVER".equals(r.role())) {
                continue;
            }
            if ("SUBMITTED".equals(r.scStatus())) {
                c[1]++;
                if (r.due() == null || !r.submittedAt().isAfter(r.due())) {
                    c[2]++;
                } else {
                    c[3]++;
                }
            } else {
                c[4]++;
            }
        }
        Map<UUID, String> names = names(per.keySet());
        List<InterviewerRow> out = new ArrayList<>();
        int expected = 0;
        int onTime = 0;
        for (var e : per.entrySet()) {
            int[] c = e.getValue();
            int exp = c[1] + c[4];
            expected += exp;
            onTime += c[2];
            out.add(new InterviewerRow(e.getKey(), names.getOrDefault(e.getKey(), ""), c[0], c[1], c[2], c[3], c[4],
                    rate(c[2], exp)));
        }
        out.sort(Comparator.comparing(InterviewerRow::interviews).reversed().thenComparing(InterviewerRow::name));
        return new InterviewerActivity(p[0], p[1], interviews.size(), expected, onTime, rate(onTime, expected), out);
    }

    /** Org units the caller's report permission covers, memoised per call. */
    private final class Scope {
        private final Map<UUID, Boolean> seen = new HashMap<>();

        boolean covers(UUID orgUnit) {
            return seen.computeIfAbsent(orgUnit, u -> authz.can(RecruitmentPermissions.SELECTION_REPORT_VIEW,
                    new AuthorizationTarget.OrgUnit(u)));
        }
    }

    private LocalDate[] period(LocalDate from, LocalDate to) {
        LocalDate t = to == null ? clock.today() : to;
        LocalDate f = from == null ? t.minusDays(89) : from;
        if (f.isAfter(t) || f.plusYears(2).isBefore(t)) {
            throw ApiException.unprocessable("invalid-period", "The period is from <= to, at most two years");
        }
        return new LocalDate[] {f, t};
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        TenantUserDirectory dir = users.getIfAvailable();
        Map<UUID, String> out = new HashMap<>();
        if (dir != null && !ids.isEmpty()) {
            dir.findAll(SelectionContexts.tenant(), ids).forEach(u -> out.put(u.userAccountId(),
                    u.displayName() != null ? u.displayName() : u.login()));
        }
        return out;
    }

    static List<String> bucketLabels() {
        List<String> labels = new ArrayList<>();
        labels.add("<" + BUCKETS.getFirst().toPlainString());
        for (int i = 0; i + 1 < BUCKETS.size(); i++) {
            labels.add(BUCKETS.get(i).toPlainString() + "-" + BUCKETS.get(i + 1).toPlainString());
        }
        labels.add(">=" + BUCKETS.getLast().toPlainString());
        return labels;
    }

    static String bucket(BigDecimal v) {
        List<String> labels = bucketLabels();
        for (int i = 0; i < BUCKETS.size(); i++) {
            if (v.compareTo(BUCKETS.get(i)) < 0) {
                return labels.get(i);
            }
        }
        return labels.getLast();
    }

    private static BigDecimal rate(int part, int whole) {
        return whole == 0 ? null : BigDecimal.valueOf(part).divide(BigDecimal.valueOf(whole), 4, RoundingMode.HALF_UP);
    }

    private static java.sql.Timestamp start(LocalDate d) {
        return java.sql.Timestamp.from(d.atStartOfDay(VN).toInstant());
    }

    private static Instant ts(java.sql.Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
