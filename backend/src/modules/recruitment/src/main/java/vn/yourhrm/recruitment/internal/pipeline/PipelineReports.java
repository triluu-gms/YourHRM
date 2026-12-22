package vn.yourhrm.recruitment.internal.pipeline;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;

/**
 * Pipeline reports without candidate PII, in the caller's {@code rec.pipeline_report.view} scope (requisition legal
 * entity / org unit / location):
 * <ul>
 *   <li>R-03 funnel: applications that ever reached each stage type (stage history), conversion from the previous
 *       reached type, and per source channel applications / hired;</li>
 *   <li>R-04 time-to-fill / time-to-hire: application → hired and requisition approval → hired (days, average and
 *       median), average time spent in each stage type (hours);</li>
 *   <li>R-09 rejection reasons: count by reason code and the stage type the application was rejected from, per
 *       opening.</li>
 * </ul>
 * Filters: opening, applied-on date range (inclusive, Vietnam dates).
 */
@Service
public class PipelineReports {

    static final List<String> FUNNEL = List.of("NEW", "SCREENING", "ASSESSMENT", "INTERVIEW", "OFFER", "PREBOARDING",
            "HIRED");

    public record Filter(UUID openingId, LocalDate from, LocalDate to) {
    }

    public record FunnelStage(String stageType, long reached, BigDecimal conversionPct) {
    }

    public record SourceRow(String sourceChannel, long applications, long hired, BigDecimal hireRatePct) {
    }

    public record Funnel(long applications, List<FunnelStage> stages, List<SourceRow> bySource) {
    }

    public record StageTime(String stageType, long transitions, BigDecimal avgHours) {
    }

    public record TimeToFill(long hires, BigDecimal avgDaysToHire, BigDecimal medianDaysToHire,
            BigDecimal avgDaysToFill, BigDecimal medianDaysToFill, List<StageTime> timeInStage) {
    }

    public record RejectionRow(UUID openingId, String openingCode, String fromStageType, String reasonCode,
            long count) {
    }

    private final RecDb db;
    private final ApplicationVisibility visibility;

    public PipelineReports(RecDb db, ApplicationVisibility visibility) {
        this.db = db;
        this.visibility = visibility;
    }

    @RecTransactional(readOnly = true)
    public Funnel funnel(Filter f) {
        Where w = where(f);
        long total = db.jdbc().sql("select count(*) from rec.application a" + ApplicationVisibility.JOINS + " where "
                + w.sql).params(w.params).query(Long.class).single();
        Map<String, Long> reached = new LinkedHashMap<>();
        db.jdbc().sql("""
                select s.stage_type, count(distinct a.id) n
                  from rec.application a""" + ApplicationVisibility.JOINS + """
                  join rec.stage_history h on h.application_id = a.id
                  join rec.pipeline_stage s on s.id = h.to_stage_id
                 where\s""" + w.sql + " group by s.stage_type").params(w.params).query()
                .listOfRows().forEach(r -> reached.put((String) r.get("stage_type"), ((Number) r.get("n")).longValue()));
        List<FunnelStage> stages = new ArrayList<>();
        Long previous = null;
        for (String type : FUNNEL) {
            long n = reached.getOrDefault(type, 0L);
            if (n == 0 && !"NEW".equals(type) && !"HIRED".equals(type) && !"OFFER".equals(type)) {
                continue;   // optional stage types nobody reached are left out
            }
            stages.add(new FunnelStage(type, n, previous == null ? null : pct(n, previous)));
            previous = n;
        }
        List<SourceRow> bySource = db.jdbc().sql("""
                select a.source_channel, count(*) n, count(*) filter (where a.status = 'HIRED') hired
                  from rec.application a""" + ApplicationVisibility.JOINS + " where " + w.sql
                + " group by a.source_channel order by n desc, a.source_channel").params(w.params)
                .query((rs, i) -> new SourceRow(rs.getString("source_channel"), rs.getLong("n"), rs.getLong("hired"),
                        pct(rs.getLong("hired"), rs.getLong("n"))))
                .list();
        return new Funnel(total, stages, bySource);
    }

    @RecTransactional(readOnly = true)
    public TimeToFill timeToFill(Filter f) {
        Where w = where(f);
        Map<String, Object> t = db.jdbc().sql("""
                select count(*) hires,
                       avg(extract(epoch from (a.hired_at - a.applied_at)) / 86400) avg_hire,
                       percentile_cont(0.5) within group (order by extract(epoch from (a.hired_at - a.applied_at)) / 86400) med_hire,
                       avg(extract(epoch from (a.hired_at - r.approved_at)) / 86400) avg_fill,
                       percentile_cont(0.5) within group (order by extract(epoch from (a.hired_at - r.approved_at)) / 86400) med_fill
                  from rec.application a""" + ApplicationVisibility.JOINS + " where a.status = 'HIRED' and " + w.sql)
                .params(w.params).query().listOfRows().getFirst();
        List<StageTime> inStage = db.jdbc().sql("""
                select s.stage_type, count(*) n, avg(extract(epoch from (x.next_at - x.changed_at)) / 3600) hours
                  from (select h.application_id, h.to_stage_id, h.changed_at,
                               lead(h.changed_at) over (partition by h.application_id order by h.changed_at, h.id) next_at
                          from rec.stage_history h) x
                  join rec.application a on a.id = x.application_id""" + ApplicationVisibility.JOINS + """
                  join rec.pipeline_stage s on s.id = x.to_stage_id
                 where x.next_at is not null and\s""" + w.sql + """

                 group by s.stage_type""").params(w.params)
                .query((rs, i) -> new StageTime(rs.getString("stage_type"), rs.getLong("n"),
                        scale(rs.getBigDecimal("hours"))))
                .list().stream().sorted((x, y) -> Integer.compare(order(x.stageType()), order(y.stageType()))).toList();
        return new TimeToFill(((Number) t.get("hires")).longValue(), scale(t.get("avg_hire")), scale(t.get("med_hire")),
                scale(t.get("avg_fill")), scale(t.get("med_fill")), inStage);
    }

    @RecTransactional(readOnly = true)
    public List<RejectionRow> rejections(Filter f) {
        Where w = where(f);
        return db.jdbc().sql("""
                select a.job_opening_id, o.code, coalesce(fs.stage_type, 'NEW') from_type, h.reason_code, count(*) n
                  from rec.application a""" + ApplicationVisibility.JOINS + """
                  join rec.stage_history h on h.application_id = a.id and h.to_status = 'REJECTED'
                  left join rec.pipeline_stage fs on fs.id = h.from_stage_id
                 where\s""" + w.sql + """

                 group by a.job_opening_id, o.code, coalesce(fs.stage_type, 'NEW'), h.reason_code
                 order by n desc, o.code, h.reason_code""").params(w.params)
                .query((rs, i) -> new RejectionRow(rs.getObject("job_opening_id", UUID.class), rs.getString("code"),
                        rs.getString("from_type"), rs.getString("reason_code"), rs.getLong("n")))
                .list();
    }

    private record Where(String sql, Map<String, Object> params) {
    }

    private Where where(Filter f) {
        SqlFragment vis = visibility.scoped(RecruitmentPermissions.PIPELINE_REPORT_VIEW);
        List<String> parts = new ArrayList<>(List.of(vis.sql()));
        Map<String, Object> p = new LinkedHashMap<>(vis.params());
        if (f.openingId() != null) {
            parts.add("a.job_opening_id = :rOpening");
            p.put("rOpening", f.openingId());
        }
        if (f.from() != null) {
            parts.add("(a.applied_at at time zone 'Asia/Ho_Chi_Minh')::date >= :rFrom");
            p.put("rFrom", f.from());
        }
        if (f.to() != null) {
            parts.add("(a.applied_at at time zone 'Asia/Ho_Chi_Minh')::date <= :rTo");
            p.put("rTo", f.to());
        }
        return new Where("(" + String.join(" and ", parts) + ")", p);
    }

    private static int order(String type) {
        int i = PipelineTemplateService.builtInStages().stream().map(PipelineTemplateService.StageInput::stageType)
                .toList().indexOf(type);
        return i < 0 ? 99 : i;
    }

    static BigDecimal pct(long n, long of) {
        return of == 0 ? null : BigDecimal.valueOf(n * 100L).divide(BigDecimal.valueOf(of), 1, RoundingMode.HALF_UP);
    }

    static BigDecimal scale(Object v) {
        if (v == null) {
            return null;
        }
        BigDecimal b = v instanceof BigDecimal bd ? bd : new BigDecimal(v.toString());
        return b.setScale(1, RoundingMode.HALF_UP);
    }
}
