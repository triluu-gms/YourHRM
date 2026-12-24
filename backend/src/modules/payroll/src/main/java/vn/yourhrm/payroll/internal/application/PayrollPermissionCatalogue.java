package vn.yourhrm.payroll.internal.application;

import static vn.yourhrm.shared.auth.api.PermissionAction.EXECUTE;
import static vn.yourhrm.shared.auth.api.PermissionAction.UPDATE;
import static vn.yourhrm.shared.auth.api.PermissionAction.VIEW;
import static vn.yourhrm.shared.auth.api.PermissionDefinition.of;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.auth.api.PermissionCatalogue;
import vn.yourhrm.shared.auth.api.PermissionDefinition;

/** Payroll's permission catalogue, registered by Core into {@code core.permission}. */
@Component
class PayrollPermissionCatalogue implements PermissionCatalogue {

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<PermissionDefinition> permissions() {
        return List.of(
                of(PayrollPermissions.COMPONENT_VIEW, VIEW, "Xem danh mục thành phần lương",
                        "View pay components"),
                of(PayrollPermissions.COMPONENT_UPDATE, UPDATE, "Cấu hình danh mục thành phần lương",
                        "Configure pay components"),
                of(PayrollPermissions.FORMULA_VIEW, VIEW, "Xem công thức và bảng tra cứu",
                        "View formulas and lookup tables"),
                of(PayrollPermissions.FORMULA_UPDATE, UPDATE, "Cấu hình công thức và bảng tra cứu",
                        "Configure formulas and lookup tables"),
                of(PayrollPermissions.PAYGROUP_VIEW, VIEW, "Xem nhóm trả lương và lịch trả lương",
                        "View pay groups and pay calendars"),
                of(PayrollPermissions.PAYGROUP_UPDATE, UPDATE, "Cấu hình nhóm trả lương và phương pháp ngày công chuẩn",
                        "Configure pay groups and the standard-day method"),
                of(PayrollPermissions.PAYGROUP_ASSIGN, UPDATE, "Gán nhân viên vào nhóm trả lương",
                        "Assign employees to pay groups"),
                of(PayrollPermissions.PAYGROUP_CONFIDENTIAL, UPDATE, "Quản lý nhóm trả lương bảo mật và người được xem",
                        "Manage confidential pay groups and their named users"),
                of(PayrollPermissions.CALENDAR_PUBLISH, EXECUTE, "Lập và công bố lịch trả lương",
                        "Generate and publish pay calendars"),
                of(PayrollPermissions.COMPENSATION_VIEW, VIEW, "Xem thang bảng lương và khung lương",
                        "View pay scales and grade bands"),
                of(PayrollPermissions.COMPENSATION_UPDATE, UPDATE, "Cấu hình thang bảng lương và khung lương",
                        "Configure pay scales and grade bands"),
                of(PayrollPermissions.BANKFILE_VIEW, VIEW, "Xem mẫu file ngân hàng", "View bank file templates"),
                of(PayrollPermissions.BANKFILE_UPDATE, UPDATE, "Cấu hình mẫu file ngân hàng",
                        "Configure bank file templates"),
                of(PayrollPermissions.BANKFILE_GENERATE, EXECUTE, "Lập và tải file chi lương ngân hàng",
                        "Generate and download bank payment files"),
                of(PayrollPermissions.GL_VIEW, VIEW, "Xem ánh xạ tài khoản kế toán", "View GL mappings"),
                of(PayrollPermissions.GL_UPDATE, UPDATE, "Cấu hình ánh xạ tài khoản kế toán",
                        "Configure GL mappings"),
                of(PayrollPermissions.GL_EXPORT, EXECUTE, "Lập và xuất bút toán lương sang ERP",
                        "Generate and export the payroll GL journal"),
                of(PayrollPermissions.RETENTION_VIEW, VIEW, "Xem thời hạn lưu trữ hồ sơ lương",
                        "View payroll retention periods"),
                of(PayrollPermissions.RETENTION_ARCHIVE, EXECUTE, "Lưu trữ dòng kết quả lương cũ (sau 36 tháng)",
                        "Archive payroll result lines older than 36 months"),
                of(PayrollPermissions.JOB_VIEW, VIEW, "Xem báo cáo job lương hằng đêm (đối chiếu kỳ công, lưu trữ)",
                        "View the payroll nightly job reports (hold reconciliation, retention)"),
                of(PayrollPermissions.JOB_RUN, EXECUTE, "Chạy job lương hằng đêm ngay",
                        "Run the payroll nightly job now"),
                of(PayrollPermissions.REMINDER_RUN, EXECUTE, "Chạy nhắc hạn lịch trả lương",
                        "Run the pay calendar reminders"),
                of(PayrollPermissions.RUN_VIEW, VIEW, "Xem bảng lương, kết quả và báo cáo ngoại lệ",
                        "View payroll runs, results and exception reports"),
                of(PayrollPermissions.RUN_UPDATE, UPDATE, "Lập, tính và hủy bảng lương",
                        "Create, calculate and cancel payroll runs"),
                of(PayrollPermissions.RUN_SUBMIT, EXECUTE, "Trình duyệt bảng lương",
                        "Submit payroll runs for approval"),
                of(PayrollPermissions.RUN_UNLOCK, EXECUTE, "Yêu cầu mở khóa bảng lương đã duyệt",
                        "Request the unlock of an approved payroll run"),
                of(PayrollPermissions.RUN_PAY, EXECUTE, "Xác nhận đã chi trả và đóng bảng lương",
                        "Mark payroll runs paid and close them"),
                of(PayrollPermissions.SETTLEMENT_VIEW, VIEW, "Xem quyết toán nghỉ việc và trợ cấp thôi việc",
                        "View the final settlements and severance of leavers"),
                of(PayrollPermissions.SETTLEMENT_UPDATE, UPDATE, "Lập, điều chỉnh và hủy quyết toán nghỉ việc",
                        "Open, adjust and cancel the final settlements of leavers"),
                of(PayrollPermissions.SIMULATION_RUN, EXECUTE, "Tính thử lương của một nhân viên",
                        "Simulate the pay of an employee"),
                of(PayrollPermissions.SI_VIEW, VIEW, "Xem lịch sử đóng BHXH", "View the SI contribution history"),
                of(PayrollPermissions.SI_UPDATE, UPDATE, "Điều chỉnh lịch sử đóng BHXH và nạp số dư đầu kỳ",
                        "Adjust the SI contribution history and load its opening balance"),
                of(PayrollPermissions.SI_DECLARATION, EXECUTE, "Lập, xuất và đối chiếu khai báo BHXH",
                        "Prepare, export and reconcile the SI declarations"),
                of(PayrollPermissions.PIT_VIEW, VIEW, "Xem thuế TNCN của nhân viên và báo cáo thuế",
                        "View the PIT of employees and the PIT reports"),
                of(PayrollPermissions.PIT_UPDATE, UPDATE, "Quản lý người nhận thu nhập vãng lai và bản cam kết 08/CK-TNCN",
                        "Maintain casual payees and 08/CK-TNCN commitments"),
                of(PayrollPermissions.PIT_SELF, VIEW, "Xem chứng từ, tổng hợp thu nhập, cam kết 08/CK và ủy quyền quyết toán thuế TNCN của bản thân",
                        "View one's own PIT certificates, annual income summary, 08/CK commitments and finalisation authorisation"),
                of(PayrollPermissions.PIT_SUBMIT_SELF, EXECUTE, "Tự nộp cam kết 08/CK-TNCN và ủy quyền quyết toán thuế TNCN",
                        "Submit one's own 08/CK-TNCN commitment and PIT finalisation authorisation"),
                of(PayrollPermissions.PIT_DECLARATION, EXECUTE, "Lập và xuất tờ khai, quyết toán và chứng từ thuế TNCN",
                        "Prepare and export the PIT returns, finalisation and certificates"),
                of(PayrollPermissions.INPUT_VIEW, VIEW, "Xem dữ liệu biến đổi của kỳ lương",
                        "View the variable inputs of a pay period"),
                of(PayrollPermissions.INPUT_UPDATE, UPDATE, "Nhập, import và hoàn tác dữ liệu biến đổi",
                        "Enter, import and roll back variable inputs"),
                of(PayrollPermissions.LOAN_VIEW, VIEW, "Xem khoản vay, tạm ứng và dư nợ của nhân viên",
                        "View employee loans, advances and balances"),
                of(PayrollPermissions.LOAN_UPDATE, UPDATE, "Quản lý khoản vay, tạm ứng và nạp dư nợ đầu kỳ",
                        "Manage loans and advances and load their opening balance"),
                of(PayrollPermissions.PAYSLIP_VIEW, VIEW, "Xem phiếu lương của nhân viên", "View employees' payslips"),
                of(PayrollPermissions.PAYSLIP_SEND, EXECUTE, "Phát hành, tạo PDF và gửi phiếu lương",
                        "Issue, render and send payslips"),
                of(PayrollPermissions.PAYSLIP_SELF, EXECUTE, "Xem phiếu lương và đặt mật khẩu phiếu lương của bản thân",
                        "View one's own payslips and set the payslip password"),
                of(PayrollPermissions.PAYSLIP_PRINT, EXECUTE, "In phiếu lương cho nhân viên không nhận được bản điện tử",
                        "Print payslips for employees who cannot receive them electronically"),
                of(PayrollPermissions.LOAN_SELF, VIEW, "Xem dư nợ vay và tạm ứng của bản thân",
                        "View one's own loan and advance balances"),
                of(PayrollPermissions.DEDUCTION_VIEW, VIEW, "Xem lệnh khấu trừ lương", "View deduction orders"),
                of(PayrollPermissions.DEDUCTION_UPDATE, UPDATE, "Quản lý lệnh khấu trừ lương",
                        "Manage deduction orders"),
                of(PayrollPermissions.OPENING_LOAD, EXECUTE, "Nạp số dư lương đầu kỳ và xem báo cáo đối chiếu",
                        "Load payroll opening balances and view the reconciliation"),
                of(PayrollPermissions.OPENING_SIGNOFF, EXECUTE, "Ký xác nhận số dư lương đầu kỳ",
                        "Sign off the payroll opening balances"),
                of(PayrollPermissions.GOLDEN_VERIFY, EXECUTE, "Chạy bộ golden test lương với gói tham số pháp lý nháp",
                        "Run the payroll golden pack against a draft legal pack"),
                of(PayrollPermissions.GOLDEN_SIGNOFF, EXECUTE, "Ký xác nhận kết quả golden test của gói tham số pháp lý",
                        "Sign off the golden-pack result of a legal pack version"),
                // Dev2 pay-p2
                of(PayrollPermissions.RUN_REVERSE, EXECUTE, "Yêu cầu đảo ngược bảng lương đã chi trả",
                        "Request the reversal of a paid payroll run"),
                of(PayrollPermissions.CLOSE_RULE_VIEW, VIEW, "Xem quy tắc chặn đóng kỳ lương",
                        "View the payroll close blockers"),
                of(PayrollPermissions.CLOSE_RULE_UPDATE, UPDATE, "Cấu hình quy tắc chặn đóng kỳ lương",
                        "Configure the payroll close blockers"),
                of(PayrollPermissions.BONUS_RULE_VIEW, VIEW, "Xem quy tắc và danh sách hưởng lương tháng 13 / thưởng Tết",
                        "View the 13th-month / Tết bonus rules and eligibility lists"),
                of(PayrollPermissions.BONUS_RULE_UPDATE, UPDATE, "Cấu hình quy tắc, tính danh sách hưởng lương tháng 13 / thưởng Tết",
                        "Configure the 13th-month / Tết bonus rules and compute their eligibility"),
                // end Dev2 pay-p2
                // Dev1 pay-p2
                of(PayrollPermissions.FORMULA_TRIAL, EXECUTE, "Chạy thử công thức với một nhân viên và kỳ lương",
                        "Try a formula on one employee and pay period"),
                of(PayrollPermissions.TEMPLATE_APPLY, EXECUTE, "Áp dụng mẫu cấu hình lương Việt Nam",
                        "Apply the Vietnamese payroll starter template"),
                of(PayrollPermissions.FX_VIEW, VIEW, "Xem chính sách tỷ giá và tỷ giá đã dùng khi tính lương",
                        "View the exchange-rate policies and the rates payroll runs used"),
                of(PayrollPermissions.FX_UPDATE, UPDATE, "Cấu hình chính sách tỷ giá cho lương ngoại tệ",
                        "Configure the exchange-rate policies of foreign-currency salaries"),
                of(PayrollPermissions.ESTIMATE_RUN, EXECUTE, "Ước tính chi phí lương (gross/net, chi phí người sử dụng lao động)",
                        "Estimate pay cost (gross/net, employer cost)"),
                of(PayrollPermissions.INPUT_API, EXECUTE, "Đẩy dữ liệu biến đổi qua API",
                        "Push variable inputs through the API"),
                of(PayrollPermissions.COSTALLOC_VIEW, VIEW, "Xem quy tắc và kết quả phân bổ chi phí lương",
                        "View the pay cost allocation rules and results"),
                of(PayrollPermissions.COSTALLOC_UPDATE, UPDATE, "Cấu hình và thực hiện phân bổ chi phí lương",
                        "Configure and run the pay cost allocation"));
    }
}
