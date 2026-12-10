package vn.yourhrm.saas.api;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One report or exportable list that a module registers in the single report catalogue (BR-SAAS-046, US-SAAS-046 /
 * 049) through a {@link ReportProvider}. The framework (SaaS) owns the catalogue, the parameter form, the preview, the
 * file formats, the data-scope and masking contract and the export audit; the module owns the query.
 *
 * @param code             unique code, {@code <module>.<name>}, e.g. {@code hr.employees}
 * @param module           owner module: core, hr, att, pay or rec (the code starts with it)
 * @param kind             {@link Kind#REPORT}: listed in the catalogue; {@link Kind#LIST}: the export of a list screen
 *                         (US-SAAS-049), not listed but exported through the list-export endpoint
 * @param category         grouping in the catalogue, e.g. {@code HEADCOUNT}, {@code AUDIT}
 * @param permission       the permission whose data scope and field-mask level apply (Core's scope predicate);
 *                         the caller must hold it to see or run the report
 * @param exportPermission extra permission needed to download a file (null: {@code permission} suffices)
 * @param featureKey       entitlement feature that must be enabled (null: baseline, always available)
 * @param dataSource       where the rows come from, shown in the catalogue (e.g. {@code OLTP})
 * @param parameters       the parameter form (list filters for a LIST)
 * @param columns          the columns in default order; a list export may select a subset (the visible ones)
 */
public record ReportDefinition(String code, String module, Kind kind, String nameVi, String nameEn,
        String descriptionVi, String descriptionEn, String category, String permission, String exportPermission,
        String featureKey, String dataSource, List<Parameter> parameters, List<Column> columns) {

    /** Same shape as permission codes: {@code <module>.<name>}. */
    public static final Pattern CODE = Pattern.compile("^[a-z]+\\.[a-z0-9_]+$");

    public ReportDefinition {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(module, "module");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(nameVi, "nameVi");
        Objects.requireNonNull(nameEn, "nameEn");
        Objects.requireNonNull(permission, "permission");
        if (!CODE.matcher(code).matches() || !code.startsWith(module + ".")) {
            throw new IllegalArgumentException("Report code " + code + " must be <module>.<name> of module " + module);
        }
        parameters = parameters == null ? List.of() : List.copyOf(parameters);
        columns = List.copyOf(columns);
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("Report " + code + " has no column");
        }
        if (columns.stream().map(Column::key).distinct().count() != columns.size()) {
            throw new IllegalArgumentException("Report " + code + " has duplicate column keys");
        }
        dataSource = dataSource == null ? "OLTP" : dataSource;
    }

    public enum Kind {
        REPORT, LIST
    }

    /** Parameter types; the framework converts the request values before the provider sees them. */
    public enum ParamType {
        /** {@link String} */
        TEXT,
        /** {@link java.time.LocalDate}, ISO date */
        DATE,
        /** {@link java.time.LocalDate} on the first day of the month ({@code 2027-01} or an ISO date) */
        MONTH,
        /** {@link Long} */
        INTEGER,
        /** {@link Boolean} */
        BOOLEAN,
        /** {@link java.util.UUID} */
        UUID,
        /** {@link String}, one of {@link Parameter#options()} */
        ENUM
    }

    /** One parameter of the form. {@code defaultValue} uses the request syntax (e.g. {@code ACTIVE}). */
    public record Parameter(String name, ParamType type, boolean required, String labelVi, String labelEn,
            List<String> options, String defaultValue) {

        public Parameter {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
            options = options == null ? List.of() : List.copyOf(options);
        }

        public static Parameter of(String name, ParamType type, boolean required, String labelVi, String labelEn) {
            return new Parameter(name, type, required, labelVi, labelEn, List.of(), null);
        }
    }

    /** Value types of the cells; drives formatting in xlsx / PDF / CSV. */
    public enum ColumnType {
        TEXT, INTEGER, DECIMAL, MONEY, DATE, DATETIME, BOOLEAN
    }

    /**
     * Field-level classification for masking (BR-CORE-034): the framework masks {@link #PII} values unless the caller's
     * level for the report permission shows personal data, and {@link #PAY} values unless it shows pay. A P3 value
     * (identity number, tax code, bank account) is never a column: providers expose only masked / last-4 forms.
     */
    public enum Sensitivity {
        NONE, PII, PAY
    }

    public record Column(String key, String labelVi, String labelEn, ColumnType type, Sensitivity sensitivity) {

        public Column {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(type, "type");
            sensitivity = sensitivity == null ? Sensitivity.NONE : sensitivity;
        }

        public static Column of(String key, String labelVi, String labelEn, ColumnType type) {
            return new Column(key, labelVi, labelEn, type, Sensitivity.NONE);
        }
    }
}
