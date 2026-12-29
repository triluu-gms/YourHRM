package vn.yourhrm.recruitment.internal.report;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.cost.HiringReports;
import vn.yourhrm.recruitment.internal.offer.SelectionReportService;
import vn.yourhrm.recruitment.internal.pipeline.PipelineReports;
import vn.yourhrm.recruitment.internal.plan.PlanActualService;
import vn.yourhrm.recruitment.internal.plan.PlanActualService.Figures;
import vn.yourhrm.recruitment.internal.plan.PlanActualService.LineActual;
import vn.yourhrm.recruitment.internal.plan.PlanActualService.OrgUnitActual;
import vn.yourhrm.recruitment.internal.plan.PlanActualService.PlanActual;
import vn.yourhrm.recruitment.internal.requisition.RequisitionAgeingReport;
import vn.yourhrm.saas.api.ReportDefinition;
import vn.yourhrm.saas.api.ReportDefinition.Column;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.api.ReportDefinition.ParamType;
import vn.yourhrm.saas.api.ReportDefinition.Parameter;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.saas.api.ReportProvider;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The Recruitment reports in the SaaS report catalogue (D-rec-dev1-18, BR-SAAS-046): preview, xlsx / CSV / PDF export
 * and the export audit come from the framework; the rows come from the existing report services, which keep their own
 * data-scope and masking checks (the framework passes the same permission, so its scope is the same).
 *
 * <ul>
 *   <li>R-01 {@code rec.plan_vs_actual} and R-02 {@code rec.requisition_ageing} (planning slice): typed columns, one
 *       row per plan line / org unit / total and per requisition. R-01's cost column is PAY-classified and already
 *       null without {@code rec.plan.cost_view}.</li>
 *   <li>R-03, R-04, R-09 ({@link PipelineReports}), R-07, R-08 ({@link SelectionReportService}), R-05, R-06,
 *       R-10..R-13 ({@link HiringReports}): called as services only (other slices own them and change them this round),
 *       written in the long layout of {@link ReportFields} so a new field such as R-13's recruiter dimension shows up
 *       without a change here.</li>
 * </ul>
 * Period parameters are inclusive dates; R-05/R-06/R-10..R-13 take an exclusive end, so {@code to + 1} is passed.
 * Without a period the last 90 days are reported.
 */
@Component
class RecruitmentReportProvider implements ReportProvider {

    static final String MODULE = "rec";
    static final String PLAN_VS_ACTUAL = "rec.plan_vs_actual";
    static final String REQUISITION_AGEING = "rec.requisition_ageing";
    static final int DEFAULT_DAYS = 90;

    /** A report of another slice, run through its service and written as long rows. */
    private record Generic(String code, String brdId, String nameVi, String nameEn, String category,
            String permission, boolean opening) {
    }

    private static final List<Generic> GENERIC = List.of(
            new Generic("rec.funnel", "R-03", "Phễu tuyển dụng", "Recruitment funnel", "PIPELINE",
                    RecruitmentPermissions.PIPELINE_REPORT_VIEW, true),
            new Generic("rec.time_to_fill", "R-04", "Thời gian tuyển / thời gian lấp chỗ", "Time to fill / hire",
                    "PIPELINE", RecruitmentPermissions.PIPELINE_REPORT_VIEW, true),
            new Generic("rec.rejection_reasons", "R-09", "Lý do loại hồ sơ", "Rejection reasons", "PIPELINE",
                    RecruitmentPermissions.PIPELINE_REPORT_VIEW, true),
            new Generic("rec.offer_analytics", "R-07", "Phân tích offer", "Offer analytics", "SELECTION",
                    RecruitmentPermissions.SELECTION_REPORT_VIEW, false),
            new Generic("rec.interviewer_activity", "R-08", "Hoạt động người phỏng vấn", "Interviewer activity",
                    "SELECTION", RecruitmentPermissions.SELECTION_REPORT_VIEW, false),
            new Generic("rec.source_effectiveness", "R-05", "Hiệu quả nguồn tuyển", "Source effectiveness", "HIRING",
                    RecruitmentPermissions.HIRING_REPORT_VIEW, false),
            new Generic("rec.recruitment_cost", "R-06", "Chi phí tuyển dụng", "Recruitment cost", "HIRING",
                    RecruitmentPermissions.COST_VIEW, false),
            new Generic("rec.referrals", "R-10", "Chương trình giới thiệu", "Referral programme", "HIRING",
                    RecruitmentPermissions.HIRING_REPORT_VIEW, false),
            new Generic("rec.diversity", "R-11", "Đa dạng (ẩn danh, tổng hợp)", "Diversity (anonymised, aggregated)",
                    "HIRING", RecruitmentPermissions.HIRING_REPORT_VIEW, false),
            new Generic("rec.privacy_compliance", "R-12", "Tuân thủ bảo vệ dữ liệu cá nhân", "Privacy compliance",
                    "PRIVACY", RecruitmentPermissions.PRIVACY_VIEW, false),
            new Generic("rec.quality_of_hire", "R-13", "Chất lượng tuyển dụng", "Quality of hire", "HIRING",
                    RecruitmentPermissions.HIRING_REPORT_VIEW, false));

    private static final List<Column> LONG_COLUMNS = List.of(
            Column.of("section", "Nhóm", "Section", ColumnType.TEXT),
            Column.of("item", "Mục", "Item", ColumnType.TEXT),
            Column.of("metric", "Chỉ tiêu", "Metric", ColumnType.TEXT),
            Column.of("value", "Giá trị", "Value", ColumnType.DECIMAL),
            Column.of("text", "Giá trị (chữ)", "Value (text)", ColumnType.TEXT));

    private static final Parameter FROM = Parameter.of("from", ParamType.DATE, false, "Từ ngày", "From");
    private static final Parameter TO = Parameter.of("to", ParamType.DATE, false, "Đến ngày", "To");
    private static final Parameter OPENING = Parameter.of("openingId", ParamType.UUID, false, "Vị trí tuyển dụng",
            "Job opening");

    private final PlanActualService planActuals;
    private final RequisitionAgeingReport ageing;
    private final PipelineReports pipeline;
    private final SelectionReportService selection;
    private final HiringReports hiring;

    RecruitmentReportProvider(PlanActualService planActuals, RequisitionAgeingReport ageing, PipelineReports pipeline,
            SelectionReportService selection, HiringReports hiring) {
        this.planActuals = planActuals;
        this.ageing = ageing;
        this.pipeline = pipeline;
        this.selection = selection;
        this.hiring = hiring;
    }

    @Override
    public String module() {
        return MODULE;
    }

    @Override
    public List<ReportDefinition> reports() {
        List<ReportDefinition> out = new ArrayList<>();
        out.add(new ReportDefinition(PLAN_VS_ACTUAL, MODULE, Kind.REPORT, "R-01 Kế hoạch nhân sự và thực tế",
                "R-01 Headcount plan vs actual",
                "Định biên, ngân sách so với thực tế, đang tuyển, đã nhận offer chưa vào làm, chênh lệch; theo dòng kế"
                        + " hoạch, đơn vị và tổng. Cho một phiên bản kế hoạch, hoặc kế hoạch đã duyệt của pháp nhân"
                        + " tại ngày.",
                "Budget HC / cost vs actual, open, accepted-not-started and variance per plan line, org unit and in"
                        + " total, for a plan version or the approved plan of a legal entity on a date.",
                "PLANNING", RecruitmentPermissions.PLANNING_REPORT_VIEW, null, null, "OLTP",
                List.of(Parameter.of("planId", ParamType.UUID, false, "Phiên bản kế hoạch", "Plan version"),
                        Parameter.of("legalEntityId", ParamType.UUID, false, "Pháp nhân", "Legal entity"),
                        Parameter.of("asOf", ParamType.DATE, false, "Tại ngày", "As of")),
                List.of(Column.of("level", "Cấp", "Level", ColumnType.TEXT),
                        Column.of("org_unit_code", "Mã đơn vị", "Org unit code", ColumnType.TEXT),
                        Column.of("org_unit_name", "Đơn vị", "Org unit", ColumnType.TEXT),
                        Column.of("position", "Vị trí", "Position", ColumnType.TEXT),
                        Column.of("remap_status", "Cần chuyển đơn vị", "Remap", ColumnType.TEXT),
                        Column.of("budget_hc", "Định biên", "Budget HC", ColumnType.INTEGER),
                        Column.of("budget_fte", "FTE kế hoạch", "Budget FTE", ColumnType.DECIMAL),
                        Column.of("actual_hc", "Thực tế", "Actual HC", ColumnType.INTEGER),
                        Column.of("actual_fte", "FTE thực tế", "Actual FTE", ColumnType.DECIMAL),
                        Column.of("open_vacancies", "Đang tuyển", "Open vacancies", ColumnType.INTEGER),
                        Column.of("accepted_not_started", "Đã nhận offer, chưa vào", "Accepted, not started",
                                ColumnType.INTEGER),
                        Column.of("pending_approval", "Chờ duyệt", "Pending approval", ColumnType.INTEGER),
                        Column.of("variance", "Chênh lệch", "Variance", ColumnType.INTEGER),
                        new Column("budget_cost_period", "Ngân sách kỳ", "Period budget", ColumnType.MONEY,
                                Sensitivity.PAY))));
        out.add(new ReportDefinition(REQUISITION_AGEING, MODULE, Kind.REPORT, "R-02 Tình trạng và tuổi yêu cầu tuyển"
                + " dụng", "R-02 Requisition status and ageing",
                "Yêu cầu tuyển dụng theo trạng thái, số ngày mở và thời gian duyệt (từ lần trình cuối đến lúc duyệt)",
                "Requisitions by status, days open and approval cycle time (from the last submission to approval)",
                "PLANNING", RecruitmentPermissions.PLANNING_REPORT_VIEW, null, null, "OLTP",
                List.of(Parameter.of("legalEntityId", ParamType.UUID, false, "Pháp nhân", "Legal entity"),
                        Parameter.of("orgUnitId", ParamType.UUID, false, "Đơn vị", "Org unit"),
                        Parameter.of("status", ParamType.TEXT, false, "Trạng thái", "Status"),
                        Parameter.of("includeClosed", ParamType.BOOLEAN, false, "Gồm cả yêu cầu đã đóng",
                                "Include closed")),
                List.of(Column.of("code", "Mã yêu cầu", "Requisition", ColumnType.TEXT),
                        Column.of("org_unit_name", "Đơn vị", "Org unit", ColumnType.TEXT),
                        Column.of("classification", "Phân loại", "Classification", ColumnType.TEXT),
                        Column.of("status", "Trạng thái", "Status", ColumnType.TEXT),
                        Column.of("vacancies", "Số lượng", "Vacancies", ColumnType.INTEGER),
                        Column.of("filled", "Đã tuyển", "Filled", ColumnType.INTEGER),
                        Column.of("reserved", "Đang giữ chỗ", "Reserved", ColumnType.INTEGER),
                        Column.of("open_vacancies", "Còn trống", "Open", ColumnType.INTEGER),
                        Column.of("created_at", "Ngày tạo", "Created", ColumnType.DATETIME),
                        Column.of("submitted_at", "Trình lần cuối", "Last submitted", ColumnType.DATETIME),
                        Column.of("approved_at", "Ngày duyệt", "Approved", ColumnType.DATETIME),
                        Column.of("closed_at", "Ngày đóng", "Closed", ColumnType.DATETIME),
                        Column.of("days_open", "Số ngày mở", "Days open", ColumnType.INTEGER),
                        Column.of("approval_days", "Thời gian duyệt (ngày)", "Approval cycle (days)",
                                ColumnType.DECIMAL),
                        Column.of("ageing_bucket", "Nhóm tuổi", "Ageing bucket", ColumnType.TEXT))));
        for (Generic g : GENERIC) {
            List<Parameter> params = g.opening() ? List.of(OPENING, FROM, TO) : List.of(FROM, TO);
            out.add(new ReportDefinition(g.code(), MODULE, Kind.REPORT, g.brdId() + " " + g.nameVi(),
                    g.brdId() + " " + g.nameEn(),
                    "Dạng dọc: mỗi dòng một chỉ tiêu (nhóm, mục, chỉ tiêu, giá trị); mặc định 90 ngày gần nhất",
                    "Long layout: one row per metric (section, item, metric, value); default the last 90 days",
                    g.category(), g.permission(), null, null, "OLTP", params, LONG_COLUMNS));
        }
        return out;
    }

    @Override
    public void run(Query q, RowSink sink) {
        String code = q.report().code();
        switch (code) {
            case PLAN_VS_ACTUAL -> planVsActual(q, sink);
            case REQUISITION_AGEING -> requisitionAgeing(q, sink);
            default -> {
                Object result = generic(code, q);
                for (ReportFields.Row r : ReportFields.flatten(result)) {
                    sink.row(r.section(), r.item(), r.metric(), r.value(), r.text());
                }
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ R-01

    private void planVsActual(Query q, RowSink sink) {
        UUID planId = (UUID) q.param("planId");
        UUID le = (UUID) q.param("legalEntityId");
        PlanActual p;
        if (planId != null) {
            p = planActuals.planActual(planId, RecruitmentPermissions.PLANNING_REPORT_VIEW);
        } else if (le != null) {
            p = planActuals.approvedPlanActual(le, q.asOf(), RecruitmentPermissions.PLANNING_REPORT_VIEW);
        } else {
            throw ApiException.unprocessable("plan-or-legal-entity-required", "Give planId or legalEntityId");
        }
        for (LineActual l : p.lines()) {
            figures(sink, "LINE", l.orgUnitCode(), l.orgUnitName(),
                    l.proposedPositionRef() != null ? l.proposedPositionRef()
                            : l.positionId() == null ? null : l.positionId().toString(),
                    l.remapStatus(), l.figures());
        }
        for (OrgUnitActual u : p.orgUnits()) {
            figures(sink, "ORG_UNIT", u.orgUnitCode(), u.orgUnitName(), null, null, u.figures());
        }
        figures(sink, "TOTAL", p.planCode(), "v" + p.planVersion(), null, null, p.total());
    }

    private static void figures(RowSink sink, String level, String code, String name, String position, String remap,
            Figures f) {
        sink.row(level, code, name, position, remap, f.budgetHc(), f.budgetFte(), f.actualHc(), f.actualFte(),
                f.openVacancies(), f.acceptedNotStarted(), f.pendingApproval(), f.variance(), f.budgetCostPeriod());
    }

    // ------------------------------------------------------------------------------------------------ R-02

    private void requisitionAgeing(Query q, RowSink sink) {
        RequisitionAgeingReport.Report r = ageing.report((UUID) q.param("legalEntityId"),
                (UUID) q.param("orgUnitId"), (String) q.param("status"),
                Boolean.TRUE.equals(q.param("includeClosed")));
        for (RequisitionAgeingReport.Row x : r.rows()) {
            sink.row(x.code(), x.orgUnitName(), x.classification(), x.status(), x.vacancies(), x.filledCount(),
                    x.reservedCount(), x.openVacancies(), x.createdAt(), x.submittedAt(), x.approvedAt(),
                    x.closedAt(), x.daysOpen(), x.approvalCycleDays(), x.ageingBucket());
        }
    }

    // ------------------------------------------------------------------------------------------------ others

    private Object generic(String code, Query q) {
        LocalDate to = q.param("to") instanceof LocalDate d ? d : q.asOf();
        LocalDate from = q.param("from") instanceof LocalDate d ? d : to.minusDays(DEFAULT_DAYS);
        if (to.isBefore(from)) {
            throw ApiException.unprocessable("invalid-period", "The period ends before it starts");
        }
        PipelineReports.Filter filter = new PipelineReports.Filter((UUID) q.param("openingId"), from, to);
        LocalDate toExclusive = to.plusDays(1);
        return switch (code) {
            case "rec.funnel" -> pipeline.funnel(filter);
            case "rec.time_to_fill" -> pipeline.timeToFill(filter);
            case "rec.rejection_reasons" -> new Rows(pipeline.rejections(filter));
            case "rec.offer_analytics" -> selection.offers(from, to);
            case "rec.interviewer_activity" -> selection.interviewers(from, to);
            case "rec.source_effectiveness" -> hiring.sourceEffectiveness(from, toExclusive);
            case "rec.recruitment_cost" -> hiring.cost(from, toExclusive);
            case "rec.referrals" -> hiring.referrals(from, toExclusive);
            case "rec.diversity" -> hiring.diversity(from, toExclusive);
            case "rec.privacy_compliance" -> hiring.privacy(from, toExclusive);
            case "rec.quality_of_hire" -> hiring.qualityOfHire(from, toExclusive);
            default -> throw ApiException.notFound("report", code);
        };
    }

    /** A plain list result, so the flattening sees it as the section {@code rows}. */
    record Rows(List<?> rows) {
    }
}
