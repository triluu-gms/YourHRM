package vn.yourhrm.payroll.internal.domain.bankfile;

/** Masks a bank account number for screens and logs (P3): only the last 4 characters are shown. */
public final class BankAccountMask {

    private BankAccountMask() {
    }

    public static String mask(String accountNo) {
        if (accountNo == null || accountNo.isBlank()) {
            return null;
        }
        String s = accountNo.strip();
        return s.length() <= 4 ? "****" : "****" + s.substring(s.length() - 4);
    }

    /** The last 4 characters ({@code account_no_last4}). */
    public static String last4(String accountNo) {
        String s = accountNo.strip();
        return s.length() <= 4 ? s : s.substring(s.length() - 4);
    }
}
