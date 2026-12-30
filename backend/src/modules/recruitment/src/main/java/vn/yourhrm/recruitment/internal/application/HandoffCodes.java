package vn.yourhrm.recruitment.internal.application;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.MasterData;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * PPL-P2C-12: the codes that travel through the hire hand-off are checked at entry against Core's master data, the
 * single source for Recruitment and People (no Recruitment catalogue of its own): gender (code list {@code GENDER}),
 * nationality ({@code core.country}, ISO 3166-1 alpha-2), contract type ({@code CONTRACT_TYPE}, within the values
 * People accepts) and job level ({@code JOB_LEVEL}). A wrong code is refused with 422 {@code unknown-code} naming the
 * field, like People's {@code PersonSupport.code}.
 *
 * <p>Nationality, contract type and job level are checked against Core only when Core holds that catalogue for the
 * tenant (the country table is loaded by the master-data release; {@code CONTRACT_TYPE} / {@code JOB_LEVEL} are
 * optional lists): an empty catalogue keeps the format / fixed-set check. {@code GENDER} is required, as in People.
 */
@Component
public class HandoffCodes {

    /** The contract types People's hire accepts (BLLĐ 2019 + PROBATION). */
    public static final Set<String> CONTRACT_TYPES = Set.of("PROBATION", "DEFINITE", "INDEFINITE", "SEASONAL",
            "APPRENTICE", "INTERNSHIP");

    private final MasterData masterData;
    private final BusinessClock clock;

    public HandoffCodes(MasterData masterData, BusinessClock clock) {
        this.masterData = masterData;
        this.clock = clock;
    }

    /** Trimmed gender code; null / blank passes as null. */
    public String gender(String field, String value) {
        String v = blank(value);
        if (v != null && !masterData.isValidCode("GENDER", v, clock.today())) {
            throw unknown(field, "GENDER", v);
        }
        return v;
    }

    /** Upper-case ISO 3166-1 alpha-2 nationality; null / blank passes as null. */
    public String nationality(String field, String value) {
        String v = blank(value);
        if (v == null) {
            return null;
        }
        v = v.toUpperCase(Locale.ROOT);
        Map<String, MasterData.Label> countries = masterData.nationalities();
        if (!v.matches("[A-Z]{2}") || (!countries.isEmpty() && !countries.containsKey(v))) {
            throw unknown(field, "COUNTRY", v);
        }
        return v;
    }

    /** Upper-case contract type within People's values (and Core's {@code CONTRACT_TYPE} when configured). */
    public String contractType(String field, String value) {
        String v = blank(value);
        if (v == null) {
            return null;
        }
        v = v.toUpperCase(Locale.ROOT);
        if (!CONTRACT_TYPES.contains(v) || !inOptionalList("CONTRACT_TYPE", v)) {
            throw unknown(field, "CONTRACT_TYPE", v);
        }
        return v;
    }

    /** Job level against Core's {@code JOB_LEVEL} when configured. */
    public String jobLevel(String field, String value) {
        String v = blank(value);
        if (v != null && !inOptionalList("JOB_LEVEL", v)) {
            throw unknown(field, "JOB_LEVEL", v);
        }
        return v;
    }

    private boolean inOptionalList(String list, String v) {
        return masterData.codeLabels(list, clock.today()).isEmpty()
                || masterData.isValidCode(list, v, clock.today());
    }

    public static ApiException unknown(String field, String list, String value) {
        return ApiException.unprocessable("unknown-code", "Code " + value + " of " + field
                + " is not an active value of Core's list " + list,
                Map.of("list", list, "value", value, "field", field, "fields", List.of(field)));
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
