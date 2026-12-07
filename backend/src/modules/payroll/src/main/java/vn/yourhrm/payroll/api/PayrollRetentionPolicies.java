package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The retention classes of payroll records and returns (US-PAY-113, BR-PAY-123) for the SaaS retention scheduler
 * ({@code saas.retention_policy}, data categories below). The years come from the Legal Parameter Service; payroll
 * never hard-codes them. A class whose parameter is missing is unresolved: its records are retained (fail closed).
 * Evaluated in the current tenant context, without a user permission check.
 */
public interface PayrollRetentionPolicies {

    /**
     * A retention class.
     *
     * @param anchor             RECORD_DATE (period end / document date) or EMPLOYMENT_END
     * @param action             RETAIN (kept, then purged by the scheduler after the period) or ARCHIVE (compacted
     *                           first, then retained)
     * @param archiveAfterMonths months before hot rows are archived (null = not archived)
     */
    record Category(String code, String paramKey, String anchor, String action, Integer archiveAfterMonths,
            String descriptionVi, String descriptionEn) {
    }

    /** A class with its years resolved for a legal entity and date ({@code years} null = unresolved, keep). */
    record Policy(String category, String paramKey, Integer years, boolean resolved, String anchor, String action,
            Integer archiveAfterMonths, String descriptionVi, String descriptionEn) {
    }

    /** [verify-legal] parameter keys and the classes: Law on Accounting 2015 art. 41, Law on Tax Administration. */
    List<Category> CATEGORIES = List.of(
            new Category("PAYROLL_RESULT", "RETENTION.PAYROLL_RECORD_YEARS", "RECORD_DATE", "ARCHIVE", 36,
                    "Bảng lương, kết quả tính lương, phiếu lương, số lũy kế", "Payroll results, payslips, YTD"),
            new Category("PAYROLL_RETURN", "RETENTION.TAX_RETURN_YEARS", "RECORD_DATE", "RETAIN", null,
                    "Tờ khai thuế TNCN, quyết toán, chứng từ khấu trừ", "PIT returns, finalisation, certificates"),
            new Category("SI_RECORD", "RETENTION.SI_RECORD_YEARS", "EMPLOYMENT_END", "RETAIN", null,
                    "Lịch sử đóng và hồ sơ khai báo BHXH", "SI contribution history and declarations"),
            new Category("BANK_PAYMENT_FILE", "RETENTION.ACCOUNTING_DOCUMENT_YEARS", "RECORD_DATE", "RETAIN", null,
                    "File và chứng từ chi lương ngân hàng", "Bank payment files"),
            new Category("GL_JOURNAL", "RETENTION.ACCOUNTING_DOCUMENT_YEARS", "RECORD_DATE", "RETAIN", null,
                    "Bút toán lương xuất sang kế toán", "Payroll GL journals"));

    List<Policy> policies(UUID legalEntityId, LocalDate asOf);

    /** The date until which records of the class anchored on {@code anchorDate} are kept; empty = keep (unresolved). */
    Optional<LocalDate> retainedUntil(String category, UUID legalEntityId, LocalDate anchorDate);
}
