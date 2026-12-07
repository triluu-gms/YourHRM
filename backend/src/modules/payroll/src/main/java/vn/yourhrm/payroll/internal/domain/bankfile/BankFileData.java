package vn.yourhrm.payroll.internal.domain.bankfile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * What a bank payment file carries (US-PAY-099/100): the payer account and the payment lines. Account numbers are P3:
 * the caller reads them from People's {@code PayeeBankAccounts} at file time, hands them here and never logs or
 * persists them in clear ({@link #toString()} masks them).
 *
 * @param reference a file reference (run number, batch id), may be null
 */
public record BankFileData(String payerAccountNo, String payerName, String payerBankCode, LocalDate paymentDate,
        String reference, String currencyCode, List<Line> lines) {

    public BankFileData {
        Objects.requireNonNull(paymentDate, "paymentDate");
        lines = List.copyOf(lines);
        currencyCode = currencyCode == null ? "VND" : currencyCode;
    }

    /**
     * One payment.
     *
     * @param transferType SAME_BANK, NAPAS or CITAD
     */
    public record Line(int lineNo, String employeeNo, String payeeName, String accountNo, String bankCode,
            String branchCode, BigDecimal amount, String currencyCode, String transferType, String description) {

        public Line {
            Objects.requireNonNull(amount, "amount");
            if (amount.signum() <= 0) {
                throw BankFileLayout.invalid("Line " + lineNo + ": the amount must be positive");
            }
            if (accountNo == null || accountNo.isBlank()) {
                throw BankFileLayout.invalid("Line " + lineNo + ": no account number");
            }
        }

        @Override
        public String toString() {
            return "Line[" + lineNo + ", " + employeeNo + ", " + bankCode + ", " + BankAccountMask.mask(accountNo)
                    + "]";
        }
    }

    public BigDecimal total() {
        return lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    public String toString() {
        return "BankFileData[" + BankAccountMask.mask(payerAccountNo) + ", " + paymentDate + ", " + lines.size()
                + " lines]";
    }
}
