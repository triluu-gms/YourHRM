package vn.yourhrm.saas.internal.domain.integration;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The scopes an API client may hold (BR-SAAS-056, D-dev4-03): one {@code <resource>:read} per public API resource,
 * {@code webhooks:read} / {@code webhooks:write} for the subscription endpoints, plus two data scopes that lift the
 * masking of the public API: {@code personal_data:read} (date of birth, contact data: P2 personal data) and
 * {@code pay_data:read} (amounts). P3 data (ID number, tax code, SI number, bank account) is never served, whatever
 * the scopes.
 */
public final class ApiScopes {

    public static final String PERSONAL_DATA = "personal_data:read";
    public static final String PAY_DATA = "pay_data:read";
    public static final String WEBHOOKS_READ = "webhooks:read";
    public static final String WEBHOOKS_WRITE = "webhooks:write";

    /** A scope with its labels. */
    public record Scope(String code, String labelVi, String labelEn) {
    }

    private static final Map<String, Scope> ALL = new LinkedHashMap<>();

    static {
        add("org_units:read", "Đọc đơn vị tổ chức", "Read organisation units");
        add("positions:read", "Đọc vị trí", "Read positions");
        add("employees:read", "Đọc nhân viên", "Read employees");
        add("assignments:read", "Đọc phân công", "Read assignments");
        add("contracts:read", "Đọc hợp đồng lao động", "Read labour contracts");
        add("attendance:read", "Đọc bảng công ngày", "Read daily timesheets");
        add("leave:read", "Đọc đơn nghỉ phép và số dư phép", "Read leave requests and balances");
        add("payroll:read", "Đọc kết quả lương", "Read payroll results");
        add(PERSONAL_DATA, "Xem dữ liệu cá nhân (ngày sinh, liên hệ)", "See personal data (birth date, contacts)");
        add(PAY_DATA, "Xem số tiền lương", "See pay amounts");
        add(WEBHOOKS_READ, "Đọc đăng ký webhook", "Read webhook subscriptions");
        add(WEBHOOKS_WRITE, "Đăng ký webhook", "Manage webhook subscriptions");
    }

    private static void add(String code, String vi, String en) {
        ALL.put(code, new Scope(code, vi, en));
    }

    private ApiScopes() {
    }

    public static List<Scope> all() {
        return List.copyOf(ALL.values());
    }

    public static boolean isKnown(String scope) {
        return ALL.containsKey(scope);
    }

    /** The unknown ones among {@code scopes} (sorted), empty when all are known. */
    public static Set<String> unknown(Collection<String> scopes) {
        Set<String> out = new TreeSet<>();
        for (String s : scopes) {
            if (!isKnown(s)) {
                out.add(s);
            }
        }
        return out;
    }

    /** The read scope of a public resource, e.g. {@code employees} → {@code employees:read}. */
    public static String readScopeOf(String resource) {
        return resource.replace('-', '_') + ":read";
    }
}
