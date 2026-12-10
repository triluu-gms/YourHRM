package vn.yourhrm.saas.internal.application.legal;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** JSON of legal values for views: numbers stay exact ({@code BigDecimal}). */
final class Json {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private Json() {
    }

    static String write(Object value) {
        return value == null ? null : value instanceof String s ? s
                : value instanceof java.math.BigDecimal d ? d.toPlainString() : JSON.writeValueAsString(value);
    }

    static Object parse(String json) {
        return JSON.readValue(json, Object.class);
    }
}
