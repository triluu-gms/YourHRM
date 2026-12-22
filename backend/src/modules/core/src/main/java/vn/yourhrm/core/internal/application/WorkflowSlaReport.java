package vn.yourhrm.core.internal.application;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The SLA report of the workflow console (BR-CORE-057): per process type and step, the tasks with an SLA assigned in
 * a period — how many were decided, decided on time, breached, still open and overdue now, and the average hours to a
 * decision (calendar hours).
 */
@Service
public class WorkflowSlaReport {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int MAX_DAYS = 366;

    private final JdbcClient jdbc;

    public WorkflowSlaReport(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Row(String processTypeCode, String processNameVi, String processNameEn, String stepKey,
            long tasks, long decided, long decidedOnTime, long breached, long openOverdue, Double avgHoursToDecide,
            Double onTimeRate) {
    }

    @Transactional(readOnly = true)
    public List<Row> report(LocalDate from, LocalDate to, String processTypeCode) {
        if (from == null || to == null || to.isBefore(from) || from.plusDays(MAX_DAYS).isBefore(to)) {
            throw ApiException.unprocessable("invalid-period", "from..to is required, at most " + MAX_DAYS + " days");
        }
        return jdbc.sql("""
                        select i.process_type_code, pt.name_vi, pt.name_en, t.step_key, count(*),
                               count(*) filter (where t.status = 'COMPLETED'),
                               count(*) filter (where t.status = 'COMPLETED' and t.acted_at <= t.due_at),
                               count(*) filter (where t.escalated_at is not null
                                                   or (t.status = 'COMPLETED' and t.acted_at > t.due_at)
                                                   or (t.status = 'PENDING' and t.due_at < now())),
                               count(*) filter (where t.status = 'PENDING' and t.due_at < now()),
                               avg(extract(epoch from (t.acted_at - t.created_at)) / 3600.0)
                                   filter (where t.status = 'COMPLETED')
                          from core.workflow_task t
                          join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                         where t.tenant_id = :t and t.due_at is not null and t.step_type <> 'FYI'
                           and t.created_at >= :from and t.created_at < :to
                           and (cast(:p as text) is null or i.process_type_code = :p)
                         group by 1, 2, 3, 4 order by 1, 4""")
                .param("t", TenantContext.current().tenantId())
                .param("from", Timestamp.from(from.atStartOfDay(VN).toInstant()))
                .param("to", Timestamp.from(to.plusDays(1).atStartOfDay(VN).toInstant()))
                .param("p", processTypeCode)
                .query((rs, n) -> {
                    long decided = rs.getLong(6);
                    long onTime = rs.getLong(7);
                    Object avg = rs.getObject(10);
                    return new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                            decided, onTime, rs.getLong(8), rs.getLong(9),
                            avg == null ? null : Math.round(((Number) avg).doubleValue() * 10) / 10.0,
                            decided == 0 ? null : Math.round(onTime * 1000.0 / decided) / 10.0);
                })
                .list();
    }
}
