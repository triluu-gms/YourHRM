package vn.yourhrm.payroll.internal.domain.bankfile;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Plans the payment lines of an approved run for one payer account (US-PAY-100, BR-PAY-110; decision P16-01). Pure
 * and deterministic: the same payees, accounts and rules give the same lines in the same order.
 *
 * <ul>
 * <li>Each payee with a positive net is paid in full into its REMAINDER (default) salary account; splitting over
 * several accounts (PERCENT / FIXED) is P2 (BR-PAY-111). A payee without a usable account is reported
 * ({@link Missing}) and left out of the file; a payee with a zero or negative net is skipped.</li>
 * <li>Transfer type: the payee's bank is the payer's bank: {@code SAME_BANK}; otherwise interbank, {@code CITAD} when
 * the amount reaches the tenant's CITAD threshold ({@code citadFromAmount}, null = never), else {@code NAPAS}.</li>
 * <li>Lines are ordered by employee number, then employment id, and numbered from 1 per file.</li>
 * </ul>
 */
public final class PaymentPlanner {

    public static final String SAME_BANK = "SAME_BANK";
    public static final String INTERBANK = "INTERBANK";
    public static final String BOTH = "BOTH";

    private PaymentPlanner() {
    }

    /** An account of the payee as People returns it ({@code splitType} REMAINDER / PERCENT / FIXED). */
    public record Account(String bankCode, String branchCode, String accountNo, String holderName, String currencyCode,
            String splitType) {

        @Override
        public String toString() {
            return "Account[" + bankCode + ", " + BankAccountMask.mask(accountNo) + ", " + splitType + "]";
        }
    }

    /** A payee of the run: its net pay and its active salary accounts on the payment date. */
    public record Payee(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String fullName,
            BigDecimal net, List<Account> accounts) {

        public Payee {
            accounts = accounts == null ? List.of() : List.copyOf(accounts);
        }
    }

    /** A planned payment line (account number in clear: P3, never logged; {@link #toString()} masks it). */
    public record Planned(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String payeeName,
            String bankCode, String branchCode, String accountNo, BigDecimal amount, String currencyCode,
            String transferType) {

        public String scope() {
            return SAME_BANK.equals(transferType) ? SAME_BANK : INTERBANK;
        }

        @Override
        public String toString() {
            return "Planned[" + employeeNo + ", " + bankCode + ", " + BankAccountMask.mask(accountNo) + ", "
                    + transferType + "]";
        }
    }

    /** @param reason NO_ACCOUNT (no active REMAINDER account) or CURRENCY (account not in the run currency) */
    public record Missing(UUID employmentId, String employeeNo, String fullName, BigDecimal net, String reason) {
    }

    public record Plan(List<Planned> lines, List<Missing> missing, int skipped) {

        public List<Planned> scope(String scope) {
            return BOTH.equals(scope) ? lines : lines.stream().filter(l -> l.scope().equals(scope)).toList();
        }
    }

    public static Plan plan(List<Payee> payees, String payerBankCode, String currencyCode,
            BigDecimal citadFromAmount) {
        String payerBank = norm(payerBankCode);
        String ccy = currencyCode == null ? "VND" : currencyCode;
        List<Payee> ordered = new ArrayList<>(payees);
        ordered.sort(Comparator.comparing((Payee p) -> Objects.toString(p.employeeNo(), ""))
                .thenComparing(p -> p.employmentId().toString()));
        List<Planned> lines = new ArrayList<>();
        List<Missing> missing = new ArrayList<>();
        int skipped = 0;
        for (Payee p : ordered) {
            if (p.net() == null || p.net().signum() <= 0) {
                skipped++;
                continue;
            }
            Account a = p.accounts().stream().filter(x -> "REMAINDER".equals(x.splitType())
                    && x.accountNo() != null && !x.accountNo().isBlank()).reduce((x, y) -> y).orElse(null);
            if (a == null) {
                missing.add(new Missing(p.employmentId(), p.employeeNo(), p.fullName(), p.net(), "NO_ACCOUNT"));
                continue;
            }
            if (a.currencyCode() != null && !a.currencyCode().equals(ccy)) {
                missing.add(new Missing(p.employmentId(), p.employeeNo(), p.fullName(), p.net(), "CURRENCY"));
                continue;
            }
            String bank = norm(a.bankCode());
            String type = bank != null && bank.equals(payerBank) ? SAME_BANK
                    : citadFromAmount != null && p.net().compareTo(citadFromAmount) >= 0 ? "CITAD" : "NAPAS";
            String name = a.holderName() == null || a.holderName().isBlank() ? p.fullName() : a.holderName();
            lines.add(new Planned(p.runEmployeeId(), p.employmentId(), p.personId(), p.employeeNo(), name, bank,
                    a.branchCode(), a.accountNo().strip(), p.net(), ccy, type));
        }
        return new Plan(List.copyOf(lines), List.copyOf(missing), skipped);
    }

    private static String norm(String bank) {
        return bank == null || bank.isBlank() ? null : bank.strip().toUpperCase(Locale.ROOT);
    }
}
