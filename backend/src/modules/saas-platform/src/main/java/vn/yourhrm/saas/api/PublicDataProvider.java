package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.shared.auth.api.MaskLevel;
import vn.yourhrm.shared.auth.api.ScopePredicate;

/**
 * SPI of the public REST API {@code /api/public/v1} (BR-SAAS-055): a module publishes read-only resources of its own
 * data (Core: org units, positions; People: employees, assignments, contracts; T&amp;A: daily timesheets, leave
 * requests and balances; Payroll: payroll results). SaaS owns the protocol (authentication of the API client, scopes,
 * rate limits, pagination, error model, OpenAPI document, masking); the module owns the query and runs it in its own
 * transaction on its own pool, so SaaS never reads another schema.
 *
 * <p>Contract of {@link #list}: rows of {@link Query#resource()} inside {@link Query#scope()} (the API client's
 * legal-entity restriction, or the whole tenant), ordered by {@code id} (UUIDv7) ascending, strictly after
 * {@link Query#after()} when set, at most {@link Query#limit()} + 1 rows (the extra row tells the framework that
 * another page exists). Each item is a map of the declared {@link Field} names; {@code id} is mandatory. A provider
 * never returns a P3 value (ID number, tax code, SI number, bank account): not even masked. The framework blanks the
 * {@link Sensitivity#PII} / {@link Sensitivity#PAY} fields the client may not see and drops undeclared keys.
 */
public interface PublicDataProvider {

    /** Owner module: core, hr, att or pay. */
    String module();

    List<Resource> resources();

    List<Map<String, Object>> list(Query query);

    /** Value types of the fields and filters (OpenAPI types). */
    enum FieldType {
        STRING, UUID, DATE, DATETIME, INTEGER, DECIMAL, BOOLEAN
    }

    /** A field of the resource's items. */
    record Field(String name, FieldType type, Sensitivity sensitivity, String description) {

        public Field {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            sensitivity = sensitivity == null ? Sensitivity.NONE : sensitivity;
        }

        public static Field of(String name, FieldType type, String description) {
            return new Field(name, type, Sensitivity.NONE, description);
        }
    }

    /** A query parameter the resource understands (besides {@code cursor} and {@code limit}). */
    record Filter(String name, FieldType type, String description) {
    }

    /**
     * One published resource.
     *
     * @param name       path segment under {@code /api/public/v1}, e.g. {@code employees}, {@code leave-requests}
     * @param scope      the API client scope needed, e.g. {@code employees:read}
     * @param featureKey entitlement the tenant must hold (e.g. {@code module.att}); null = baseline
     */
    record Resource(String name, String module, String scope, String featureKey, String summaryEn, String summaryVi,
            List<Field> fields, List<Filter> filters) {

        public static final Pattern NAME = Pattern.compile("^[a-z][a-z-]*[a-z]$");

        public Resource {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(scope, "scope");
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("Resource name " + name + " must be kebab-case");
            }
            fields = List.copyOf(fields);
            filters = filters == null ? List.of() : List.copyOf(filters);
            if (fields.stream().noneMatch(f -> f.name().equals("id"))) {
                throw new IllegalArgumentException("Resource " + name + " has no id field");
            }
        }
    }

    /**
     * Reads one item from a JDBC row whose column labels are the field names (quote camelCase aliases in SQL, e.g.
     * {@code select e.id, e.employee_no as "employeeNo"}); values are converted by the field types.
     */
    static Map<String, Object> row(java.sql.ResultSet rs, List<Field> fields) throws java.sql.SQLException {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (Field f : fields) {
            Object v = switch (f.type()) {
                case UUID -> rs.getObject(f.name(), UUID.class);
                case DATE -> rs.getObject(f.name(), LocalDate.class);
                case DATETIME -> {
                    java.sql.Timestamp t = rs.getTimestamp(f.name());
                    yield t == null ? null : t.toInstant();
                }
                case INTEGER -> {
                    long l = rs.getLong(f.name());
                    yield rs.wasNull() ? null : l;
                }
                case DECIMAL -> rs.getBigDecimal(f.name());
                case BOOLEAN -> {
                    boolean b = rs.getBoolean(f.name());
                    yield rs.wasNull() ? null : b;
                }
                default -> rs.getString(f.name());
            };
            out.put(f.name(), v);
        }
        return out;
    }

    /**
     * One page request.
     *
     * @param filters   converted filter values by name ({@link FieldType#UUID} → {@link UUID}, DATE → {@link LocalDate},
     *                  INTEGER → {@link Long}, BOOLEAN → {@link Boolean}, else {@link String}); absent = null
     * @param asOf      business date of effective-dated data (filter {@code asOf}, default today)
     * @param after     the last id of the previous page, null for the first page
     * @param scope     rows the client may read (its legal-entity restriction or the whole tenant)
     * @param maskLevel what the client may see; the framework masks again, providers may use it in masking views
     */
    record Query(String resource, Map<String, Object> filters, LocalDate asOf, UUID after, int limit,
            ScopePredicate scope, MaskLevel maskLevel) {

        public Object filter(String name) {
            return filters.get(name);
        }
    }
}
