package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;

/**
 * The columns left out of the full tenant export by design (SAAS-P2C-01/02): every {@code *_bidx} column (platform,
 * {@link TenantExportExclusion#BLIND_INDEX}) plus what modules declare through
 * {@link TenantExportContributor#excludedColumns()} and {@link TenantExportExclusions}. Shared by the export and its
 * coverage report so both apply the same rule.
 */
final class ExportExclusions {

    /** Who excludes a {@code *_bidx} column. */
    static final String PLATFORM = "platform";

    /**
     * One declared exclusion; {@code table} / {@code column} null when the declared name cannot be read as a column of
     * the declarer's table ({@code problem} says why).
     */
    record Excl(String by, String declared, String table, String column, TenantExportExclusion reason,
            String problem) {
    }

    private ExportExclusions() {
    }

    static boolean blindIndex(String column) {
        return column != null && column.endsWith("_bidx");
    }

    /** Every exclusion the registered beans declare (malformed names are kept with their problem). */
    static List<Excl> declared(ObjectProvider<TenantExportContributor> contributors,
            ObjectProvider<TenantExportExclusions> exclusions) {
        List<Excl> out = new ArrayList<>();
        contributors.orderedStream().forEach(c -> out.addAll(ofContributor(c.getClass().getName(), c.table(),
                c.excludedColumns())));
        exclusions.orderedStream().forEach(e -> out.addAll(ofExclusions(e.getClass().getName(), e.excludedColumns())));
        return out;
    }

    /** A contributor declares bare column names of its own table. */
    static List<Excl> ofContributor(String by, String table, Map<String, TenantExportExclusion> map) {
        List<Excl> out = new ArrayList<>();
        if (map != null) {
            map.forEach((col, reason) -> out.add(col != null && !col.contains(".")
                    ? new Excl(by, col, table, col, reason, null)
                    : new Excl(by, col, null, null, reason, "COLUMN_OF_ANOTHER_TABLE")));
        }
        return out;
    }

    /** An exclusions bean declares {@code schema.table.column}. */
    static List<Excl> ofExclusions(String by, Map<String, TenantExportExclusion> map) {
        List<Excl> out = new ArrayList<>();
        if (map != null) {
            map.forEach((name, reason) -> {
                int dot = name == null ? -1 : name.lastIndexOf('.');
                if (dot <= 0 || name.indexOf('.') == dot || dot == name.length() - 1) {
                    out.add(new Excl(by, name, null, null, reason, "INVALID_COLUMN_NAME"));
                } else {
                    out.add(new Excl(by, name, name.substring(0, dot), name.substring(dot + 1), reason, null));
                }
            });
        }
        return out;
    }

    /**
     * The exclusions applied to one table of the export: its {@code *_bidx} columns, then every readable declaration
     * of the table with a reason, for a column the table has ({@code columns}). A declared BLIND_INDEX on another
     * column is ignored (coverage reports it).
     */
    static Map<String, TenantExportExclusion> forTable(String table, Collection<String> columns, List<Excl> declared) {
        Map<String, TenantExportExclusion> out = new LinkedHashMap<>();
        for (String c : columns) {
            if (blindIndex(c)) {
                out.put(c, TenantExportExclusion.BLIND_INDEX);
            }
        }
        for (Excl e : declared) {
            if (e.problem() == null && table.equals(e.table()) && e.reason() != null && columns.contains(e.column())
                    && (e.reason() != TenantExportExclusion.BLIND_INDEX || blindIndex(e.column()))) {
                out.putIfAbsent(e.column(), e.reason());
            }
        }
        return out;
    }

    /**
     * The schema of the module a declaring class belongs to ({@code vn.yourhrm.<module>...}), or null when it is not a
     * module class (tests).
     */
    static String moduleSchema(String className) {
        if (className == null || !className.startsWith("vn.yourhrm.")) {
            return null;
        }
        String rest = className.substring("vn.yourhrm.".length());
        String module = rest.contains(".") ? rest.substring(0, rest.indexOf('.')) : rest;
        return switch (module) {
            case "core" -> "core";
            case "people" -> "hr";
            case "attendance" -> "att";
            case "payroll" -> "pay";
            case "recruitment" -> "rec";
            case "saas" -> "saas";
            default -> null;
        };
    }
}
