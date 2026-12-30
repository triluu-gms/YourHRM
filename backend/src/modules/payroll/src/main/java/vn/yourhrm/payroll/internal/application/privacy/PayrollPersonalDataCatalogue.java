package vn.yourhrm.payroll.internal.application.privacy;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;

/**
 * The personal-data categories Payroll keeps (BR-SAAS-079, PDPL 2025 / Decree 13/2023 {@code [verify-legal]}): the
 * data map of {@code pay} for the SaaS inventory. Retention categories are those of
 * {@code PayrollRetentionPolicies} (years from the Legal Parameter Service). Salary, tax and bank data are financial
 * data, sensitive under Decree 13 art. 2(4)(h).
 */
@Component
class PayrollPersonalDataCatalogue implements PersonalDataCatalogue {

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<Category> categories() {
        return List.of(
                new Category("PAY_IDENTIFIER", "pay", "Định danh thuế / BHXH (bản sao từ Nhân sự)",
                        "Tax / SI identifiers (copy of People's)", SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Kê khai thuế TNCN, chứng từ khấu trừ, khai báo BHXH",
                        "PIT returns, withholding certificates, SI declarations",
                        List.of("pay.employee_pay_profile.tax_code_enc", "pay.employee_pay_profile.si_number_enc",
                                "pay.employee_pay_profile.full_name", "pay.employee_pay_profile.employee_no"),
                        "PAYROLL_RETURN", null),
                new Category("PAY_RESULT", "pay", "Kết quả tính lương, phiếu lương, số lũy kế",
                        "Payroll results, payslips, YTD", SENSITIVE, "P2", CONTRACT,
                        "Trả lương theo hợp đồng lao động, sổ sách kế toán",
                        "Paying wages under the labour contract, accounting records",
                        List.of("pay.run_input_snapshot.payload", "pay.run_employee.gross_amount",
                                "pay.run_employee.net_amount", "pay.result_line.amount", "pay.payslip.content",
                                "pay.ytd_balance.amount", "pay.variable_input.amount"),
                        "PAYROLL_RESULT", null),
                new Category("PAY_SI", "pay", "Lịch sử đóng BHXH, BHYT, BHTN", "SI contribution history",
                        SENSITIVE, "P2", LEGAL_OBLIGATION, "Đóng và khai báo bảo hiểm bắt buộc",
                        "Mandatory insurance contributions and declarations",
                        List.of("pay.si_contribution.basis_amount", "pay.si_contribution.ee_amount",
                                "pay.si_declaration_line.new_basis_amount"),
                        "SI_RECORD", null),
                new Category("PAY_PIT", "pay", "Thuế TNCN đã khấu trừ, quyết toán, cam kết 08",
                        "PIT withheld, finalisation, 08 commitments", SENSITIVE, "P2", LEGAL_OBLIGATION,
                        "Khấu trừ, kê khai và quyết toán thuế TNCN", "PIT withholding, filing and finalisation",
                        List.of("pay.pit_withholding.pit_amount", "pay.pit_finalisation_line.pit_payable_amount",
                                "pay.pit_certificate.pit_withheld_amount", "pay.pit_commitment.estimated_income_amount"),
                        "PAYROLL_RETURN", null),
                new Category("PAY_BANK", "pay", "Tài khoản nhận lương trong file chi lương",
                        "Accounts in bank payment files", SENSITIVE, "P3", CONTRACT, "Chi trả lương qua ngân hàng",
                        "Paying wages by bank transfer",
                        List.of("pay.bank_payment_line.account_no_enc", "pay.bank_payment_line.payee_name",
                                "pay.bank_payment_line.amount"),
                        "BANK_PAYMENT_FILE", null),
                new Category("PAY_DEDUCTION", "pay", "Khoản vay, tạm ứng, khấu trừ, quyết toán nghỉ việc",
                        "Loans, advances, deductions, final settlement", SENSITIVE, "P2", CONTRACT,
                        "Thu hồi khoản vay, tạm ứng, bồi thường; trả trợ cấp thôi việc",
                        "Recovering loans, advances and damages; severance",
                        List.of("pay.loan.principal_amount", "pay.deduction_order.amount",
                                "pay.final_settlement.severance_amount"),
                        "PAYROLL_RESULT", null),
                new Category("PAY_CASUAL_PAYEE", "pay", "Người nhận thu nhập vãng lai",
                        "Casual income payees", SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Khấu trừ thuế TNCN 10 % / 20 % và cấp chứng từ", "PIT withholding and certificates",
                        List.of("pay.casual_payee.full_name", "pay.casual_payee.national_id_enc",
                                "pay.casual_payee.tax_code_enc", "pay.casual_payee.account_no_enc"),
                        "PAYROLL_RETURN", null),
                new Category("PAY_PAYSLIP_PASSWORD", "pay", "Mật khẩu phiếu lương PDF", "Payslip PDF password",
                        BASIC, "P3", CONTRACT, "Bảo vệ phiếu lương gửi qua e-mail",
                        "Protecting e-mailed payslips",
                        List.of("pay.payslip_delivery_preference.pdf_password_enc"), null, null));
    }
}
