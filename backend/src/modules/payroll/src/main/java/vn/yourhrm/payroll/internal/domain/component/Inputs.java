package vn.yourhrm.payroll.internal.domain.component;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;
import vn.yourhrm.shared.common.error.ApiException;

/** Small input helpers shared by the component rules (422 problems). */
final class Inputs {

    private Inputs() {
    }

    static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, String code, String what) {
        String v = upperOrNull(raw);
        if (v != null) {
            for (E e : type.getEnumConstants()) {
                if (e.name().equals(v)) {
                    return e;
                }
            }
        }
        throw invalid(code, what + " is one of " + Arrays.stream(type.getEnumConstants()).map(Enum::name)
                .collect(Collectors.joining(", ")));
    }

    static String upperOrNull(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    static String textOrNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
