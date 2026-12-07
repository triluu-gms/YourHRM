package vn.yourhrm.shared.workflow.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helpers for {@link ProcessTypeDefinition#summarySchema()}: a request about one employee carries who it is for
 * ({@code employeeNo}, {@code employeeName}; FE-BUG-009, US-CORE-059), so the approver never decides blind.
 */
public final class SummarySchemas {

    /** Summary key of the subject employee's number. */
    public static final String EMPLOYEE_NO = "employeeNo";
    /** Summary key of the subject employee's (display) name. */
    public static final String EMPLOYEE_NAME = "employeeName";

    private SummarySchemas() {
    }

    /** An object schema with the given properties plus the subject employee's number and name. */
    public static Map<String, Object> aboutEmployee(Map<String, Object> properties) {
        Map<String, Object> all = new LinkedHashMap<>();
        all.put(EMPLOYEE_NO, Map.of("type", "string"));
        all.put(EMPLOYEE_NAME, Map.of("type", "string"));
        all.putAll(properties);
        return Map.of("type", "object", "properties", Map.copyOf(all));
    }
}
