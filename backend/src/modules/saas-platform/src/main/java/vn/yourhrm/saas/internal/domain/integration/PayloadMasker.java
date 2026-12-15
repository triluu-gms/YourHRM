package vn.yourhrm.saas.internal.domain.integration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Masks the request / response summaries of the integration hub's execution log (BR-SAAS-068, "log thực thi kèm
 * payload (che dữ liệu cá nhân)"): values of keys that name personal or secret data are replaced, long digit runs
 * (ID numbers, tax codes, bank accounts, phone numbers) keep their last 4 digits, e-mail addresses keep the domain.
 * Amounts and ids stay readable so a failed run can be diagnosed.
 */
public final class PayloadMasker {

    public static final String MASK = "***";
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            ".*(name|birth|gender|address|phone|mobile|email|mail|national|identity|idno|cccd|cmnd|passport|tax|mst"
                    + "|bank|account|iban|card|si_?number|insurance_?no|salary|password|secret|token|key|credential"
                    + "|signature).*");
    private static final Pattern DIGITS = Pattern.compile("\\d{9,}");
    private static final Pattern UUID = Pattern.compile("^[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}$");
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@([^@\\s]+)");
    private static final int MAX_DEPTH = 6;
    private static final int MAX_ITEMS = 50;

    private PayloadMasker() {
    }

    public static Map<String, Object> mask(Map<String, ?> in) {
        return in == null ? Map.of() : maskMap(in, 0);
    }

    private static Map<String, Object> maskMap(Map<String, ?> in, int depth) {
        Map<String, Object> out = new LinkedHashMap<>();
        int n = 0;
        for (Map.Entry<String, ?> e : in.entrySet()) {
            if (n++ >= MAX_ITEMS) {
                out.put("…", (in.size() - MAX_ITEMS) + " more");
                break;
            }
            String k = e.getKey();
            boolean idLike = k.endsWith("Id") || k.endsWith("_id") || k.equals("id") || k.endsWith("Ids");
            if (!idLike && SENSITIVE_KEY.matcher(k.toLowerCase(Locale.ROOT)).matches() && !isAmountKey(k)) {
                out.put(k, e.getValue() == null ? null : MASK);
            } else {
                out.put(k, value(e.getValue(), depth + 1));
            }
        }
        return out;
    }

    private static boolean isAmountKey(String k) {
        String l = k.toLowerCase(Locale.ROOT);
        return (l.endsWith("count") && !l.endsWith("account")) || l.endsWith("total") || l.equals("currency");
    }

    @SuppressWarnings("unchecked")
    private static Object value(Object v, int depth) {
        if (depth > MAX_DEPTH) {
            return MASK;
        }
        if (v instanceof Map<?, ?> m) {
            return maskMap((Map<String, ?>) m, depth);
        }
        if (v instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < Math.min(l.size(), MAX_ITEMS); i++) {
                out.add(value(l.get(i), depth + 1));
            }
            if (l.size() > MAX_ITEMS) {
                out.add((l.size() - MAX_ITEMS) + " more");
            }
            return out;
        }
        if (v instanceof String s) {
            if (UUID.matcher(s).matches()) {
                return s;
            }
            String masked = EMAIL.matcher(s).replaceAll(MASK + "@$1");
            return DIGITS.matcher(masked).replaceAll(r -> MASK + r.group().substring(r.group().length() - 4));
        }
        return v;
    }
}
