package vn.yourhrm.people.internal.application.report;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.PeopleLegalParameters;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Periodic report on the use of foreign workers (BR-PPL-143, Dev2 ppl-p2; Decree 152/2020 Art. 6 as amended by
 * Decree 219/2025 [verify-legal]): every foreign national employed by the legal entity during the period, with the
 * work permit (or exemption) that covers them, and the totals by nationality, new and left. Periods, due dates and
 * the form come from the legal parameters {@code report.foreign_worker.periods} and {@code report.foreign_worker.form}
 * (never constants). Generated, submitted and acknowledged through {@link StatutoryReportService} (type
 * FOREIGN_WORKER). No P3 identifier is printed: the permit number (P2) identifies the worker to the authority.
 */
@Service
public class ForeignWorkerReportService {

    public static final String PERIODS = "report.foreign_worker.periods";
    public static final String FORM = "report.foreign_worker.form";
    public static final String TYPE = "FOREIGN_WORKER";
    static final String HOME_NATIONALITY = "VN";

    public record Row(String employeeNo, String fullName, String nationalityCode, String genderCode,
            LocalDate birthDate, LocalDate hireDate, LocalDate endDate, String permitType, String permitNo,
            String jobTitleOnPermit, LocalDate permitFrom, LocalDate permitTo, boolean newInPeriod,
            boolean leftInPeriod) {
    }

    public record ForeignWorkerReport(UUID legalEntityId, String periodCode, LocalDate periodStart,
            LocalDate periodEnd, LocalDate dueDate, String formCode, String titleVi, List<Row> rows,
            int employedAtEnd, int hiredInPeriod, int leftInPeriod, int withoutValidPermit,
            Map<String, Integer> byNationality) {
    }

    private final HrDb db;
    private final PeopleLegalParameters legal;
    private final LabourReportService reports;

    public ForeignWorkerReportService(HrDb db, PeopleLegalParameters legal, LabourReportService reports) {
        this.db = db;
        this.legal = legal;
        this.reports = reports;
    }

    @HrTransactional(readOnly = true)
    public ForeignWorkerReport build(UUID legalEntityId, int year, String periodCode) {
        reports.requireLegalEntity(PeoplePermissions.STATUTORY_REPORT_VIEW, PeoplePermissions.STATUTORY_REPORT_EXECUTE,
                legalEntityId);
        LabourReportService.Period p = period(legalEntityId, year, periodCode);
        Map<String, Object> form = legal.require(FORM, new Scope(legalEntityId, null), p.end()).asMap();
        UUID t = TenantContext.current().tenantId();
        List<Row> rows = db.jdbc().sql("""
                        select e.employee_no, p.full_name, p.nationality_code, p.gender_code, p.birth_date,
                               e.hire_date, e.end_date, w.permit_type, w.permit_no, w.job_title_on_permit,
                               w.valid_from, w.valid_to
                          from hr.employment e
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join lateral (
                                select x.permit_type, x.permit_no, x.job_title_on_permit, x.valid_from, x.valid_to
                                  from hr.work_permit x
                                 where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                   and x.status in ('ACTIVE','EXPIRED')
                                   and x.valid_from <= :e and (x.valid_to is null or x.valid_to > :s)
                                 order by x.valid_from desc limit 1) w on true
                         where e.tenant_id = :t and e.legal_entity_id = :le
                           and e.status not in ('CANCELLED','PRE_HIRE')
                           and coalesce(p.nationality_code, :home) <> :home
                           and e.hire_date <= :e and (e.end_date is null or e.end_date >= :s)
                         order by e.employee_no""")
                .param("t", t).param("le", legalEntityId).param("s", p.start()).param("e", p.end())
                .param("home", HOME_NATIONALITY)
                .query((rs, n) -> {
                    LocalDate hire = rs.getObject(6, LocalDate.class);
                    LocalDate end = rs.getObject(7, LocalDate.class);
                    return new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getObject(5, LocalDate.class), hire, end, rs.getString(8), rs.getString(9),
                            rs.getString(10), rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class),
                            !hire.isBefore(p.start()), end != null && !end.isAfter(p.end()));
                })
                .list();
        Map<String, Integer> byNationality = new TreeMap<>();
        int atEnd = 0;
        int noPermit = 0;
        for (Row r : rows) {
            if (r.endDate() == null || r.endDate().isAfter(p.end())) {
                atEnd++;
                byNationality.merge(r.nationalityCode(), 1, Integer::sum);
                if (r.permitType() == null) {
                    noPermit++;
                }
            }
        }
        return new ForeignWorkerReport(legalEntityId, p.code(), p.start(), p.end(), p.due(),
                String.valueOf(form.getOrDefault("form_code", "")), String.valueOf(form.getOrDefault("title_vi",
                        "Báo cáo tình hình sử dụng người lao động nước ngoài")),
                rows, atEnd, (int) rows.stream().filter(Row::newInPeriod).count(),
                (int) rows.stream().filter(Row::leftInPeriod).count(), noPermit, byNationality);
    }

    byte[] excel(ForeignWorkerReport r) {
        List<String> title = new ArrayList<>();
        title.add(r.titleVi() + (r.formCode().isBlank() ? "" : " (Mẫu " + r.formCode() + ")"));
        title.add("Kỳ báo cáo: " + ExcelSheet.date(r.periodStart()) + " - " + ExcelSheet.date(r.periodEnd()));
        title.add("Số NLĐ nước ngoài cuối kỳ: " + r.employedAtEnd() + "; tăng trong kỳ: " + r.hiredInPeriod()
                + "; giảm trong kỳ: " + r.leftInPeriod() + "; chưa có giấy phép / xác nhận miễn: "
                + r.withoutValidPermit());
        Map<String, Integer> nat = new LinkedHashMap<>(r.byNationality());
        title.add("Theo quốc tịch: " + nat);
        List<String> headers = List.of("STT", "Mã NV", "Họ và tên", "Quốc tịch", "Giới tính", "Ngày sinh",
                "Ngày vào làm", "Ngày nghỉ việc", "Loại giấy phép", "Số giấy phép", "Vị trí công việc theo GP",
                "GP từ ngày", "GP đến ngày");
        List<List<Object>> rows = new ArrayList<>();
        int i = 1;
        for (Row x : r.rows()) {
            List<Object> row = new ArrayList<>();
            row.add(i++);
            row.add(x.employeeNo());
            row.add(x.fullName());
            row.add(x.nationalityCode());
            row.add("F".equals(x.genderCode()) ? "Nữ" : "M".equals(x.genderCode()) ? "Nam" : "");
            row.add(x.birthDate());
            row.add(x.hireDate());
            row.add(x.endDate());
            row.add(x.permitType() == null ? "CHƯA CÓ" : x.permitType());
            row.add(x.permitNo());
            row.add(x.jobTitleOnPermit());
            row.add(x.permitFrom());
            row.add(x.permitTo() == null ? null : x.permitTo().minusDays(1));
            rows.add(row);
        }
        return ExcelSheet.write("NLDNN", title, headers, rows);
    }

    /** A period of {@code year} ({@code code} e.g. H1 / H2) from {@code report.foreign_worker.periods}. */
    LabourReportService.Period period(UUID legalEntityId, int year, String code) {
        Map<String, Object> periods = legal.require(PERIODS, new Scope(legalEntityId, null), LocalDate.of(year, 1, 1))
                .asMap();
        if (code == null || !(periods.get(code) instanceof Map<?, ?> p)) {
            throw ApiException.unprocessable("invalid-report-period", "Unknown foreign-worker report period " + code,
                    Map.of("allowed", List.copyOf(periods.keySet())));
        }
        try {
            LocalDate start = LocalDate.of(year + num(p, "start_year_offset", 0), num(p, "start_month", null), 1);
            LocalDate end = java.time.YearMonth.of(year + num(p, "end_year_offset", 0), num(p, "end_month", null))
                    .atEndOfMonth();
            LocalDate due = LocalDate.of(year + num(p, "due_year_offset", 0), num(p, "due_month", null),
                    num(p, "due_day", null));
            return new LabourReportService.Period(code, start, end, due);
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("legal-parameter-invalid", PERIODS + " period " + code
                    + " is malformed: " + e.getMessage());
        }
    }

    private static int num(Map<?, ?> m, String key, Integer fallback) {
        Object v = m.get(key);
        if (v == null) {
            if (fallback == null) {
                throw new IllegalArgumentException(key + " missing");
            }
            return fallback;
        }
        return v instanceof Number n ? n.intValue() : Integer.parseInt(v.toString());
    }
}
