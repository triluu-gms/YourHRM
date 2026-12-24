package vn.yourhrm.payroll.internal.domain.bankfile;

import java.math.BigDecimal;
import java.math.RoundingMode;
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
 * <li>Each payee with a positive net is paid into its salary accounts (BR-PAY-111, Dev4 pay-p2): first the cash
 * part of its payment method ({@link Cash}: all, a fixed amount or a % of the net, as a {@link CashLine}, outside
 * the file), then the split accounts in their People priority order (FIXED: the amount, at most what is left;
 * PERCENT: that % of the amount to transfer, rounded down to the VND), the rest into the REMAINDER (default) account.
 * Without a cash rule and split accounts the whole net goes to the REMAINDER account, as in Phase 1. A payee to be
 * paid by transfer without a usable REMAINDER account, or with more than {@value #MAX_ACCOUNTS} accounts (BR-PAY-111,
 * PAY-P2-25: Payroll does not choose among them), is reported ({@link Missing}) and left out (cash part too);
 * a payee with a zero or negative net is skipped.</li>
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

    /**
     * An account of the payee as People returns it ({@code splitType} REMAINDER / PERCENT / FIXED, {@code splitValue}
     * the amount or percentage of a split account), in People's priority order.
     */
    public record Account(String bankCode, String branchCode, String accountNo, String holderName, String currencyCode,
            String splitType, BigDecimal splitValue) {

        public Account(String bankCode, String branchCode, String accountNo, String holderName, String currencyCode,
                String splitType) {
            this(bankCode, branchCode, accountNo, holderName, currencyCode, splitType, null);
        }

        @Override
        public String toString() {
            return "Account[" + bankCode + ", " + BankAccountMask.mask(accountNo) + ", " + splitType + "]";
        }
    }

    /**
     * The cash part of a payee's payment method (BR-PAY-111): {@code type} ALL (paid fully in cash), FIXED (VND) or
     * PERCENT (of the net); null = transfer only.
     */
    public record Cash(String type, BigDecimal value) {
    }

    /** A payee of the run: its net pay, its active salary accounts on the payment date and its cash rule. */
    public record Payee(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String fullName,
            BigDecimal net, List<Account> accounts, Cash cash) {

        public Payee {
            accounts = accounts == null ? List.of() : List.copyOf(accounts);
        }

        public Payee(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String fullName,
                BigDecimal net, List<Account> accounts) {
            this(runEmployeeId, employmentId, personId, employeeNo, fullName, net, accounts, null);
        }
    }

    /** The cash part of a payee (paid outside the bank file, BR-PAY-111). */
    public record CashLine(UUID runEmployeeId, UUID employmentId, UUID personId, String employeeNo, String payeeName,
            BigDecimal amount, String currencyCode) {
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

    /**
     * @param reason NO_ACCOUNT (no active REMAINDER account), CURRENCY (account not in the run currency) or
     *               TOO_MANY_ACCOUNTS (more than {@value #MAX_ACCOUNTS} active accounts, PAY-P2-25)
     */
    public record Missing(UUID employmentId, String employeeNo, String fullName, BigDecimal net, String reason) {
    }

    public record Plan(List<Planned> lines, List<Missing> missing, int skipped, List<CashLine> cash) {

        public Plan(List<Planned> lines, List<Missing> missing, int skipped) {
            this(lines, missing, skipped, List.of());
        }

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
        List<CashLine> cash = new ArrayList<>();
        int skipped = 0;
        for (Payee p : ordered) {
            if (p.net() == null || p.net().signum() <= 0) {
                skipped++;
                continue;
            }
            BigDecimal cashAmount = cashPart(p.net(), p.cash());
            BigDecimal transfer = p.net().subtract(cashAmount);
            List<Planned> mine = new ArrayList<>();
            if (transfer.signum() > 0) {
                if (p.accounts().size() > MAX_ACCOUNTS) {
                    // BR-PAY-111 / PAY-P2-25: Payroll does not choose 2 of the accounts (BLOCK in the run's checks)
                    missing.add(new Missing(p.employmentId(), p.employeeNo(), p.fullName(), p.net(),
                            "TOO_MANY_ACCOUNTS"));
                    continue;
                }
                Account a = p.accounts().stream().filter(x -> "REMAINDER".equals(x.splitType()) && usable(x))
                        .reduce((x, y) -> y).orElse(null);
                if (a == null) {
                    missing.add(new Missing(p.employmentId(), p.employeeNo(), p.fullName(), p.net(), "NO_ACCOUNT"));
                    continue;
                }
                List<Account> splits = p.accounts().stream().filter(x -> !"REMAINDER".equals(x.splitType())
                        && usable(x) && x.splitValue() != null && x.splitValue().signum() > 0).toList();
                if (!ccy.equals(a.currencyCode() == null ? ccy : a.currencyCode()) || splits.stream()
                        .anyMatch(x -> x.currencyCode() != null && !x.currencyCode().equals(ccy))) {
                    missing.add(new Missing(p.employmentId(), p.employeeNo(), p.fullName(), p.net(), "CURRENCY"));
                    continue;
                }
                BigDecimal left = transfer;
                for (Account x : splits) {
                    BigDecimal amt = "FIXED".equals(x.splitType()) ? x.splitValue()
                            : transfer.multiply(x.splitValue()).divide(HUNDRED, 0, RoundingMode.DOWN);
                    amt = amt.min(left).setScale(0, RoundingMode.DOWN);
                    if (amt.signum() > 0) {
                        mine.add(line(p, x, amt, ccy, payerBank, citadFromAmount));
                        left = left.subtract(amt);
                    }
                }
                if (left.signum() > 0) {
                    mine.add(line(p, a, left, ccy, payerBank, citadFromAmount));
                }
            }
            lines.addAll(mine);
            if (cashAmount.signum() > 0) {
                cash.add(new CashLine(p.runEmployeeId(), p.employmentId(), p.personId(), p.employeeNo(),
                        p.fullName(), cashAmount, ccy));
            }
        }
        return new Plan(List.copyOf(lines), List.copyOf(missing), skipped, List.copyOf(cash));
    }

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** BR-PAY-111: at most 2 salary accounts (plus cash); same limit as {@code RunChecks.MAX_SALARY_ACCOUNTS}. */
    public static final int MAX_ACCOUNTS = 2;

    /** The cash part of {@code net}: all, a fixed amount (at most the net) or a % rounded down to the VND. */
    static BigDecimal cashPart(BigDecimal net, Cash cash) {
        if (cash == null || cash.type() == null) {
            return BigDecimal.ZERO;
        }
        return switch (cash.type()) {
            case "ALL" -> net;
            case "FIXED" -> cash.value() == null ? BigDecimal.ZERO : cash.value().min(net).max(BigDecimal.ZERO);
            case "PERCENT" -> cash.value() == null ? BigDecimal.ZERO
                    : net.multiply(cash.value()).divide(HUNDRED, 0, RoundingMode.DOWN).min(net);
            default -> BigDecimal.ZERO;
        };
    }

    private static boolean usable(Account x) {
        return x.accountNo() != null && !x.accountNo().isBlank();
    }

    private static Planned line(Payee p, Account a, BigDecimal amount, String ccy, String payerBank,
            BigDecimal citadFromAmount) {
        String bank = norm(a.bankCode());
        String type = bank != null && bank.equals(payerBank) ? SAME_BANK
                : citadFromAmount != null && amount.compareTo(citadFromAmount) >= 0 ? "CITAD" : "NAPAS";
        String name = a.holderName() == null || a.holderName().isBlank() ? p.fullName() : a.holderName();
        return new Planned(p.runEmployeeId(), p.employmentId(), p.personId(), p.employeeNo(), name, bank,
                a.branchCode(), a.accountNo().strip(), amount, ccy, type);
    }

    private static String norm(String bank) {
        return bank == null || bank.isBlank() ? null : bank.strip().toUpperCase(Locale.ROOT);
    }
}
