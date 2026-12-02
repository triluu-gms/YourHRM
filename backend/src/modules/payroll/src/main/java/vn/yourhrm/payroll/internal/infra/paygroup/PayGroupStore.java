package vn.yourhrm.payroll.internal.infra.paygroup;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.PlannedPeriod;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupSpec;
import vn.yourhrm.payroll.internal.domain.paygroup.StdDayMethod;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.pay_group}, {@code pay.pay_calendar} and {@code pay.pay_period} (BR-PAY-008/009). Every method runs
 * inside the caller's Payroll transaction; every write is row-audited by the database (BR-PAY-121).
 */
@Component
public class PayGroupStore {

    public record GroupRow(UUID id, PayGroupSpec spec, String status, int version) {
    }

    public record CalendarRow(UUID id, UUID payGroupId, int calendarYear, String status, Instant publishedAt,
            UUID publishedBy, int version) {
    }

    /** A stored period; {@code periodEnd} and {@code otCutoffDate} inclusive. */
    public record PeriodRow(UUID id, UUID payGroupId, UUID calendarId, LocalDate periodMonth, LocalDate periodStart,
            LocalDate periodEnd, LocalDate attendanceCutoffDate, LocalDate otCutoffDate, LocalDate attCloseDeadline,
            LocalDate approvalDeadline, LocalDate payDate, StdDayMethod stdDayMethod, BigDecimal stdDayValue,
            String status) {
    }

    private final PayDb db;

    public PayGroupStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ pay groups

    private static final String GROUP_COLUMNS = """
            select id, code, name, name_en, legal_entity_id, frequency, period_start_day, attendance_cutoff_day,
                   ot_cutoff_day, pay_day, pay_day_month_offset, att_close_offset_wd, approval_offset_wd,
                   std_day_method, std_day_value, payer_bank_account_id, approval_flow_code, payslip_template_code,
                   is_confidential, status, version
              from pay.pay_group""";

    public List<GroupRow> groups(UUID legalEntityId, String status) {
        return db.jdbc().sql(GROUP_COLUMNS + " " + """
                         where tenant_id = :t
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:st as text) is null or status = :st)
                         order by code""")
                .param("t", tenant()).param("le", legalEntityId).param("st", status)
                .query(PayGroupStore::group).list();
    }

    public Optional<GroupRow> group(UUID id) {
        return db.jdbc().sql(GROUP_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(PayGroupStore::group).optional();
    }

    /** The group, row-locked until the end of the transaction (serialises calendar generation and publication). */
    public Optional<GroupRow> lockGroup(UUID id) {
        return db.jdbc().sql(GROUP_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(PayGroupStore::group).optional();
    }

    public UUID insertGroup(PayGroupSpec s) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.pay_group (tenant_id, id, code, name, name_en, legal_entity_id, frequency,
                                   period_start_day, attendance_cutoff_day, ot_cutoff_day, pay_day,
                                   pay_day_month_offset, att_close_offset_wd, approval_offset_wd, std_day_method,
                                   std_day_value, payer_bank_account_id, approval_flow_code, payslip_template_code,
                                   is_confidential, created_by, updated_by)
                            values (:t, :id, :code, :vi, :en, :le, :freq, :start, :attCut, :otCut, :payDay, :payOff,
                                    :attOff, :apprOff, :method, :value, :bank, :flow, :tpl, :conf, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", s.code()).param("vi", s.nameVi())
                    .param("en", s.nameEn()).param("le", s.legalEntityId()).param("freq", s.frequency())
                    .param("start", s.periodStartDay()).param("attCut", s.attendanceCutoffDay())
                    .param("otCut", s.otCutoffDay()).param("payDay", s.payDay())
                    .param("payOff", s.payDayMonthOffset()).param("attOff", s.attCloseOffsetWd())
                    .param("apprOff", s.approvalOffsetWd()).param("method", s.stdDayMethod().name())
                    .param("value", s.stdDayValue()).param("bank", s.payerBankAccountId())
                    .param("flow", s.approvalFlowCode()).param("tpl", s.payslipTemplateCode())
                    .param("conf", s.confidential()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw translate(e, "pay_group_code_uq", "pay-group-code-taken",
                    "A pay group with code " + s.code() + " already exists");
        }
        return id;
    }

    /** Every setting but the code. @return false when stale */
    public boolean updateGroup(UUID id, PayGroupSpec s, String status, int version) {
        return db.jdbc().sql("""
                        update pay.pay_group
                           set name = :vi, name_en = :en, legal_entity_id = :le, frequency = :freq,
                               period_start_day = :start, attendance_cutoff_day = :attCut, ot_cutoff_day = :otCut,
                               pay_day = :payDay, pay_day_month_offset = :payOff, att_close_offset_wd = :attOff,
                               approval_offset_wd = :apprOff, std_day_method = :method, std_day_value = :value,
                               payer_bank_account_id = :bank, approval_flow_code = :flow,
                               payslip_template_code = :tpl, is_confidential = :conf, status = :status,
                               updated_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("vi", s.nameVi()).param("en", s.nameEn()).param("le", s.legalEntityId())
                .param("freq", s.frequency()).param("start", s.periodStartDay())
                .param("attCut", s.attendanceCutoffDay()).param("otCut", s.otCutoffDay())
                .param("payDay", s.payDay()).param("payOff", s.payDayMonthOffset())
                .param("attOff", s.attCloseOffsetWd()).param("apprOff", s.approvalOffsetWd())
                .param("method", s.stdDayMethod().name()).param("value", s.stdDayValue())
                .param("bank", s.payerBankAccountId()).param("flow", s.approvalFlowCode())
                .param("tpl", s.payslipTemplateCode()).param("conf", s.confidential()).param("status", status)
                .param("by", actor()).param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static GroupRow group(ResultSet rs, int n) throws SQLException {
        PayGroupSpec spec = new PayGroupSpec(rs.getString("code"), rs.getString("name"), rs.getString("name_en"),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("frequency"), rs.getInt("period_start_day"),
                rs.getObject("attendance_cutoff_day", Integer.class),
                rs.getObject("ot_cutoff_day", Integer.class), rs.getInt("pay_day"),
                rs.getInt("pay_day_month_offset"), rs.getInt("att_close_offset_wd"), rs.getInt("approval_offset_wd"),
                StdDayMethod.valueOf(rs.getString("std_day_method")), rs.getBigDecimal("std_day_value"),
                rs.getObject("payer_bank_account_id", UUID.class), rs.getString("approval_flow_code"),
                rs.getString("payslip_template_code"), rs.getBoolean("is_confidential"));
        return new GroupRow(rs.getObject("id", UUID.class), spec, rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ calendars

    private static final String CALENDAR_COLUMNS = """
            select id, pay_group_id, calendar_year, status, published_at, published_by, version
              from pay.pay_calendar""";

    public List<CalendarRow> calendars(UUID payGroupId) {
        return db.jdbc().sql(CALENDAR_COLUMNS + " where tenant_id = :t and pay_group_id = :g order by calendar_year")
                .param("t", tenant()).param("g", payGroupId).query(PayGroupStore::calendar).list();
    }

    public Optional<CalendarRow> calendar(UUID payGroupId, int year) {
        return db.jdbc().sql(CALENDAR_COLUMNS + " where tenant_id = :t and pay_group_id = :g and calendar_year = :y")
                .param("t", tenant()).param("g", payGroupId).param("y", year).query(PayGroupStore::calendar)
                .optional();
    }

    public boolean hasPublishedCalendar(UUID payGroupId) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.pay_calendar
                                        where tenant_id = :t and pay_group_id = :g and status = 'PUBLISHED')""")
                .param("t", tenant()).param("g", payGroupId).query(Boolean.class).single();
    }

    public UUID insertCalendar(UUID payGroupId, int year) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pay_calendar (tenant_id, id, pay_group_id, calendar_year, created_by,
                               updated_by)
                        values (:t, :id, :g, :y, :by, :by)""")
                .param("t", tenant()).param("id", id).param("g", payGroupId).param("y", year).param("by", actor())
                .update();
        return id;
    }

    /** DRAFT → PUBLISHED, or a republication of a PUBLISHED calendar (new stamp). */
    public void markPublished(UUID calendarId) {
        db.jdbc().sql("""
                        update pay.pay_calendar
                           set status = 'PUBLISHED', published_at = now(), published_by = :by, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("by", actor()).param("t", tenant()).param("id", calendarId).update();
    }

    public void touchCalendar(UUID calendarId) {
        db.jdbc().sql("""
                        update pay.pay_calendar set updated_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("by", actor()).param("t", tenant()).param("id", calendarId).update();
    }

    private static CalendarRow calendar(ResultSet rs, int n) throws SQLException {
        OffsetDateTime pub = rs.getObject("published_at", OffsetDateTime.class);
        return new CalendarRow(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getInt("calendar_year"), rs.getString("status"), pub == null ? null : pub.toInstant(),
                rs.getObject("published_by", UUID.class), rs.getInt("version"));
    }

    // ============================================================================================ periods

    private static final String PERIOD_COLUMNS = """
            select id, pay_group_id, pay_calendar_id, period_month, period_start, period_end, attendance_cutoff_date,
                   ot_cutoff_date, att_close_deadline, approval_deadline, pay_date, std_day_method, std_day_value,
                   status
              from pay.pay_period""";

    public List<PeriodRow> periods(UUID calendarId) {
        return db.jdbc().sql(PERIOD_COLUMNS + " where tenant_id = :t and pay_calendar_id = :c order by period_start")
                .param("t", tenant()).param("c", calendarId).query(PayGroupStore::period).list();
    }

    /** Every period of the group, any calendar, by start. */
    public List<PeriodRow> groupPeriods(UUID payGroupId) {
        return db.jdbc().sql(PERIOD_COLUMNS + " where tenant_id = :t and pay_group_id = :g order by period_start")
                .param("t", tenant()).param("g", payGroupId).query(PayGroupStore::period).list();
    }

    public Optional<PeriodRow> period(UUID payGroupId, UUID periodId) {
        return db.jdbc().sql(PERIOD_COLUMNS + " where tenant_id = :t and pay_group_id = :g and id = :id")
                .param("t", tenant()).param("g", payGroupId).param("id", periodId).query(PayGroupStore::period)
                .optional();
    }

    /** A period by id, any group. */
    public Optional<PeriodRow> period(UUID periodId) {
        return db.jdbc().sql(PERIOD_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", periodId).query(PayGroupStore::period).optional();
    }

    /** The period of the employment's ACTIVE pay group assignment covering {@code date}. */
    public Optional<PeriodRow> periodOf(UUID employmentId, LocalDate date) {
        return db.jdbc().sql(PERIOD_COLUMNS + " p " + """
                         where p.tenant_id = :t and p.period_start <= :d and p.period_end >= :d
                           and p.pay_group_id = (select a.pay_group_id from pay.pay_group_assignment a
                                                  where a.tenant_id = :t and a.employment_id = :e
                                                    and a.status = 'ACTIVE' and a.valid_during @> cast(:d as date)
                                                  limit 1)""")
                .param("t", tenant()).param("e", employmentId).param("d", date).query(PayGroupStore::period)
                .optional();
    }

    public void insertPeriod(UUID payGroupId, UUID calendarId, PlannedPeriod p) {
        try {
            db.jdbc().sql("""
                            insert into pay.pay_period (tenant_id, id, pay_group_id, pay_calendar_id, period_month,
                                   period_start, period_end, attendance_cutoff_date, ot_cutoff_date,
                                   att_close_deadline, approval_deadline, pay_date, std_day_method, std_day_value,
                                   created_by, updated_by)
                            values (:t, :id, :g, :c, :month, :start, :end, :attCut, :otCut, :attClose, :approval,
                                    :payDate, :method, :value, :by, :by)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("g", payGroupId).param("c", calendarId)
                    .param("month", p.periodMonth()).param("start", p.periodStart()).param("end", p.periodEnd())
                    .param("attCut", p.attendanceCutoffDate()).param("otCut", otCutoff(p))
                    .param("attClose", p.attCloseDeadline()).param("approval", p.approvalDeadline())
                    .param("payDate", p.payDate()).param("method", p.stdDayMethod().name())
                    .param("value", p.stdDayValue()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw translate(e, "pay_period_range_ex", "pay-period-overlap",
                    "The period " + p.periodStart() + " - " + p.periodEnd() + " overlaps an existing period of the"
                            + " pay group");
        }
    }

    /** Dates, deadlines and method of an OPEN period not used by a run (the boundaries never change here). */
    public void updatePeriod(UUID periodId, PlannedPeriod p) {
        db.jdbc().sql("""
                        update pay.pay_period
                           set attendance_cutoff_date = :attCut, ot_cutoff_date = :otCut,
                               att_close_deadline = :attClose, approval_deadline = :approval, pay_date = :payDate,
                               std_day_method = :method, std_day_value = :value, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'OPEN'""")
                .param("attCut", p.attendanceCutoffDate()).param("otCut", otCutoff(p))
                .param("attClose", p.attCloseDeadline()).param("approval", p.approvalDeadline())
                .param("payDate", p.payDate()).param("method", p.stdDayMethod().name())
                .param("value", p.stdDayValue()).param("by", actor()).param("t", tenant()).param("id", periodId)
                .update();
    }

    /** Only the periods of a DRAFT calendar are ever deleted (regeneration). */
    public void deleteDraftPeriods(UUID calendarId) {
        db.jdbc().sql("""
                        delete from pay.pay_period p
                         where p.tenant_id = :t and p.pay_calendar_id = :c
                           and exists (select 1 from pay.pay_calendar c
                                        where c.tenant_id = p.tenant_id and c.id = p.pay_calendar_id
                                          and c.status = 'DRAFT')""")
                .param("t", tenant()).param("c", calendarId).update();
    }

    /** The periods among {@code periodIds} that a payroll run (any status) refers to. */
    public Set<UUID> periodsUsedByRuns(Collection<UUID> periodIds) {
        if (periodIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(db.jdbc().sql("""
                        select distinct pay_period_id from pay.payroll_run
                         where tenant_id = :t and pay_period_id in (:ids)""")
                .param("t", tenant()).param("ids", periodIds).query(UUID.class).list());
    }

    /** A period of a PUBLISHED calendar still before approval, with its group (reminders). */
    public record DuePeriod(UUID id, UUID payGroupId, String payGroupCode, UUID legalEntityId, LocalDate periodStart,
            LocalDate periodEnd, LocalDate approvalDeadline, LocalDate payDate) {
    }

    /** OPEN / INPUT_CUTOFF periods of PUBLISHED calendars of ACTIVE groups whose approval deadline is in the range. */
    public List<DuePeriod> approvalDue(LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select p.id, p.pay_group_id, g.code, g.legal_entity_id, p.period_start, p.period_end,
                               p.approval_deadline, p.pay_date
                          from pay.pay_period p
                          join pay.pay_group g on g.tenant_id = p.tenant_id and g.id = p.pay_group_id
                          join pay.pay_calendar c on c.tenant_id = p.tenant_id and c.id = p.pay_calendar_id
                         where p.tenant_id = :t and c.status = 'PUBLISHED' and g.status = 'ACTIVE'
                           and p.status in ('OPEN', 'INPUT_CUTOFF')
                           and p.approval_deadline between :from and :to
                         order by p.approval_deadline, g.code""")
                .param("t", tenant()).param("from", from).param("to", to)
                .query((rs, n) -> new DuePeriod(rs.getObject("id", UUID.class),
                        rs.getObject("pay_group_id", UUID.class), rs.getString("code"),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("period_start", LocalDate.class),
                        rs.getObject("period_end", LocalDate.class), rs.getObject("approval_deadline", LocalDate.class),
                        rs.getObject("pay_date", LocalDate.class)))
                .list();
    }

    /** OT cut-off column: only stored when it differs from the period (an OT cut-off day is configured). */
    private static LocalDate otCutoff(PlannedPeriod p) {
        return p.otPeriodEnd().equals(p.periodEnd()) && p.otPeriodStart().equals(p.periodStart()) ? null
                : p.otPeriodEnd();
    }

    private static PeriodRow period(ResultSet rs, int n) throws SQLException {
        return new PeriodRow(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getObject("pay_calendar_id", UUID.class), rs.getObject("period_month", LocalDate.class),
                rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                rs.getObject("attendance_cutoff_date", LocalDate.class),
                rs.getObject("ot_cutoff_date", LocalDate.class), rs.getObject("att_close_deadline", LocalDate.class),
                rs.getObject("approval_deadline", LocalDate.class), rs.getObject("pay_date", LocalDate.class),
                StdDayMethod.valueOf(rs.getString("std_day_method")), rs.getBigDecimal("std_day_value"),
                rs.getString("status"));
    }

    private static ApiException translate(DataIntegrityViolationException e, String constraint, String code,
            String message) {
        if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(constraint)) {
            return ApiException.conflict(code, message);
        }
        throw e;
    }
}
