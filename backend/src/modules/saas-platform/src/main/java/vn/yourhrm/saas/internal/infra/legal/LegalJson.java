package vn.yourhrm.saas.internal.infra.legal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decoding and encoding of legal parameter values ({@code value_num} / {@code value_text} / {@code value_json}).
 * JSON numbers become {@code BigDecimal} / integers, never doubles: rates and amounts are exact (money rule).
 */
final class LegalJson {

    static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private LegalJson() {
    }

    /** The value of a row with columns {@code value_num, value_text, value_json} and the key's {@code scalar_type}. */
    static Object decode(ResultSet rs, String scalarType) throws SQLException {
        BigDecimal num = rs.getBigDecimal("value_num");
        if (num != null) {
            return num.stripTrailingZeros().scale() < 0 ? num.setScale(0) : num.stripTrailingZeros();
        }
        String text = rs.getString("value_text");
        if (text != null) {
            return "BOOL".equals(scalarType) ? Boolean.valueOf(text) : text;
        }
        String json = rs.getString("value_json");
        return json == null ? null : parse(json);
    }

    static Object parse(String json) {
        return JSON.readValue(json, Object.class);
    }

    static String write(Object value) {
        return JSON.writeValueAsString(value);
    }
}
