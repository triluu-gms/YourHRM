package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.DataTable;

/**
 * How complete the full tenant export is, without exporting a tenant (BR-SAAS-018, D-dev2-02): for every exportable
 * table, the columns the platform cannot read (ciphertext / blind indexes in {@code bytea}, columns classified
 * {@code pii:P3}) and which module {@link TenantExportContributor} supplies each one; the rest is what an export would
 * list as {@code omittedColumns}. Also checks every contributor against the catalogue (unknown table, table without
 * {@code id}, unknown column, a column the platform already exports), so a module's mistake shows in CI
 * ({@code TenantExportCoverageIT}) and in the operator console, not in a customer's archive.
 */
@Service
public class TenantExportCoverage {

    private static final Pattern PII = Pattern.compile("^pii:(P[0-3])\\b.*", Pattern.DOTALL);

    /** A column the platform export cannot read; {@code contributor} null = omitted from the archive. */
    public record ProtectedColumn(String name, String type, String piiClass, String contributor) {
    }

    public record TableCoverage(String table, boolean hasId, List<ProtectedColumn> columns) {
    }

    /** A contributor that cannot be applied as declared. */
    public record Problem(String contributor, String table, String column, String problem) {
    }

    public record Report(int tables, int protectedColumns, int contributedColumns, int omittedColumns,
            boolean complete, List<String> contributors, List<TableCoverage> coverage, List<Problem> problems) {
    }

    /** One contributor as the catalogue sees it (name = implementation class). */
    record Declared(String name, String table, Set<String> columns) {
    }

    private final LifecycleStore store;
    private final ObjectProvider<TenantExportContributor> contributors;
    private final TransactionTemplate platformTx;

    public TenantExportCoverage(LifecycleStore store, ObjectProvider<TenantExportContributor> contributors,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm) {
        this.store = store;
        this.contributors = contributors;
        this.platformTx = new TransactionTemplate(platformTm);
        this.platformTx.setReadOnly(true);
    }

    /** The coverage of the current catalogue by the registered contributors (call inside a platform context). */
    public Report report() {
        record Catalogue(List<DataTable> tables, Map<String, List<ColumnInfo>> columns) {
        }
        Catalogue c = platformTx.execute(st -> {
            List<DataTable> tables = store.tables();
            Map<String, List<ColumnInfo>> cols = new LinkedHashMap<>();
            for (DataTable t : tables) {
                cols.put(t.name(), store.columns(t.name()));
            }
            return new Catalogue(tables, cols);
        });
        List<Declared> declared = contributors.orderedStream()
                .map(x -> new Declared(x.getClass().getName(), x.table(), x.columns() == null ? Set.of()
                        : Set.copyOf(x.columns())))
                .toList();
        return of(c.tables(), c.columns(), declared);
    }

    /** The pure computation (unit tested). */
    static Report of(List<DataTable> tables, Map<String, List<ColumnInfo>> columns, List<Declared> declared) {
        Map<String, DataTable> byName = new LinkedHashMap<>();
        tables.forEach(t -> byName.put(t.name(), t));
        List<Problem> problems = new ArrayList<>();
        // table -> column -> contributor
        Map<String, Map<String, String>> supplied = new LinkedHashMap<>();
        for (Declared d : declared) {
            DataTable t = byName.get(d.table());
            if (t == null || !t.exportable()) {
                problems.add(new Problem(d.name(), d.table(), null,
                        t == null ? "UNKNOWN_TABLE" : "TABLE_NOT_EXPORTED"));
                continue;
            }
            if (!t.hasId()) {
                problems.add(new Problem(d.name(), d.table(), null, "TABLE_WITHOUT_ID"));
                continue;
            }
            Map<String, ColumnInfo> cols = new LinkedHashMap<>();
            columns.getOrDefault(d.table(), List.of()).forEach(ci -> cols.put(ci.name(), ci));
            for (String col : new TreeSet<>(d.columns())) {
                ColumnInfo ci = cols.get(col);
                if (ci == null) {
                    problems.add(new Problem(d.name(), d.table(), col, "UNKNOWN_COLUMN"));
                } else if (ci.exported()) {
                    problems.add(new Problem(d.name(), d.table(), col, "COLUMN_ALREADY_EXPORTED"));
                } else {
                    String before = supplied.computeIfAbsent(d.table(), k -> new LinkedHashMap<>()).putIfAbsent(col,
                            d.name());
                    if (before != null) {
                        problems.add(new Problem(d.name(), d.table(), col, "COLUMN_ALSO_SUPPLIED_BY " + before));
                    }
                }
            }
        }
        List<TableCoverage> coverage = new ArrayList<>();
        int protectedCount = 0;
        int contributed = 0;
        for (DataTable t : tables) {
            if (!t.exportable()) {
                continue;
            }
            List<ProtectedColumn> cols = new ArrayList<>();
            Map<String, String> mine = supplied.getOrDefault(t.name(), Map.of());
            for (ColumnInfo ci : columns.getOrDefault(t.name(), List.of())) {
                if (ci.exported()) {
                    continue;
                }
                String by = mine.get(ci.name());
                cols.add(new ProtectedColumn(ci.name(), ci.type(), piiClass(ci.description()), by));
                protectedCount++;
                if (by != null) {
                    contributed++;
                }
            }
            if (!cols.isEmpty()) {
                coverage.add(new TableCoverage(t.name(), t.hasId(), cols));
            }
        }
        coverage.sort(Comparator.comparing(TableCoverage::table));
        int omitted = protectedCount - contributed;
        List<String> names = declared.stream().map(Declared::name).distinct().sorted().toList();
        return new Report(coverage.size(), protectedCount, contributed, omitted, omitted == 0, names, coverage,
                problems);
    }

    static String piiClass(String description) {
        if (description == null) {
            return null;
        }
        Matcher m = PII.matcher(description.strip());
        return m.matches() ? m.group(1) : null;
    }
}
