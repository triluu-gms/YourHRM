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
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.saas.internal.application.lifecycle.ExportExclusions.Excl;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.DataTable;

/**
 * How complete the full tenant export is, without exporting a tenant (BR-SAAS-018, D-dev2-02): for every exportable
 * table, the columns the platform cannot read (ciphertext / blind indexes in {@code bytea}, columns classified
 * {@code pii:P3}) and which module {@link TenantExportContributor} supplies each one; the rest is what an export would
 * list as {@code omittedColumns}. Columns excluded by design (SAAS-P2C-01/02: every {@code *_bidx}, declared secrets
 * and staging data) are listed apart per table and are not omitted. Also checks every contributor and exclusion against
 * the catalogue (unknown table, table without {@code id}, unknown column, a column the platform already exports, a
 * column both excluded and supplied, a table of another module), so a module's mistake shows in CI
 * ({@code TenantExportCoverageIT}) and in the operator console, not in a customer's archive.
 */
@Service
public class TenantExportCoverage {

    private static final Pattern PII = Pattern.compile("^pii:(P[0-3])\\b.*", Pattern.DOTALL);

    /** A column the platform export cannot read; {@code contributor} null = omitted from the archive. */
    public record ProtectedColumn(String name, String type, String piiClass, String contributor) {
    }

    /** A column left out by design; {@code declaredBy} = the declaring class, or {@code platform} for *_bidx. */
    public record ExcludedColumn(String name, String type, String piiClass, TenantExportExclusion reason,
            String declaredBy) {
    }

    /** {@code columns}: protected columns (supplied or omitted); {@code excluded}: left out by design. */
    public record TableCoverage(String table, boolean hasId, List<ProtectedColumn> columns,
            List<ExcludedColumn> excluded) {
    }

    /** A contributor that cannot be applied as declared. */
    public record Problem(String contributor, String table, String column, String problem) {
    }

    /** {@code protectedColumns = contributedColumns + omittedColumns}; excluded columns are counted apart. */
    public record Report(int tables, int protectedColumns, int contributedColumns, int omittedColumns,
            int excludedColumns, boolean complete, List<String> contributors, List<TableCoverage> coverage,
            List<Problem> problems) {
    }

    /** One contributor as the catalogue sees it (name = implementation class). */
    record Declared(String name, String table, Set<String> columns) {
    }

    private final LifecycleStore store;
    private final ObjectProvider<TenantExportContributor> contributors;
    private final ObjectProvider<TenantExportExclusions> exclusions;
    private final TransactionTemplate platformTx;

    public TenantExportCoverage(LifecycleStore store, ObjectProvider<TenantExportContributor> contributors,
            ObjectProvider<TenantExportExclusions> exclusions,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm) {
        this.store = store;
        this.contributors = contributors;
        this.exclusions = exclusions;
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
        return of(c.tables(), c.columns(), declared, ExportExclusions.declared(contributors, exclusions));
    }

    static Report of(List<DataTable> tables, Map<String, List<ColumnInfo>> columns, List<Declared> declared) {
        return of(tables, columns, declared, List.of());
    }

    /** The pure computation (unit tested). */
    static Report of(List<DataTable> tables, Map<String, List<ColumnInfo>> columns, List<Declared> declared,
            List<Excl> excl) {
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
                } else if (ExportExclusions.blindIndex(col)) {
                    problems.add(new Problem(d.name(), d.table(), col, "EXCLUDED_AND_SUPPLIED BLIND_INDEX"));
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
        // table -> column -> declarer of the exclusion
        Map<String, Map<String, Excl>> excludedBy = new LinkedHashMap<>();
        for (Excl e : excl) {
            if (e.problem() != null) {
                problems.add(new Problem(e.by(), e.table(), e.declared(), e.problem()));
                continue;
            }
            String schema = ExportExclusions.moduleSchema(e.by());
            DataTable t = byName.get(e.table());
            Map<String, ColumnInfo> cols = new LinkedHashMap<>();
            columns.getOrDefault(e.table(), List.of()).forEach(ci -> cols.put(ci.name(), ci));
            String problem = null;
            if (e.reason() == null) {
                problem = "INVALID_REASON";
            } else if (schema != null && !e.table().startsWith(schema + ".")) {
                problem = "TABLE_OF_ANOTHER_MODULE";
            } else if (t == null) {
                problem = "UNKNOWN_TABLE";
            } else if (!t.exportable()) {
                problem = "TABLE_NOT_EXPORTED";
            } else if (!cols.containsKey(e.column())) {
                problem = "UNKNOWN_COLUMN";
            } else if (e.reason() == TenantExportExclusion.BLIND_INDEX && !ExportExclusions.blindIndex(e.column())) {
                problem = "BLIND_INDEX_ONLY_FOR_BIDX";
            }
            if (problem == null && supplied.getOrDefault(e.table(), Map.of()).containsKey(e.column())) {
                // the export never writes it (the exclusion wins), but the module must choose
                problems.add(new Problem(e.by(), e.table(), e.column(),
                        "EXCLUDED_AND_SUPPLIED " + supplied.get(e.table()).get(e.column())));
            }
            if (problem != null) {
                problems.add(new Problem(e.by(), e.table(), e.column(), problem));
                continue;
            }
            Excl before = excludedBy.computeIfAbsent(e.table(), k -> new LinkedHashMap<>()).putIfAbsent(e.column(), e);
            if (before != null && before.reason() != e.reason()) {
                problems.add(new Problem(e.by(), e.table(), e.column(), "EXCLUDED_TWICE " + before.by()));
            }
        }
        List<TableCoverage> coverage = new ArrayList<>();
        int protectedCount = 0;
        int contributed = 0;
        int excludedCount = 0;
        for (DataTable t : tables) {
            if (!t.exportable()) {
                continue;
            }
            List<ProtectedColumn> cols = new ArrayList<>();
            List<ExcludedColumn> excluded = new ArrayList<>();
            Map<String, String> mine = supplied.getOrDefault(t.name(), Map.of());
            Map<String, Excl> out = excludedBy.getOrDefault(t.name(), Map.of());
            for (ColumnInfo ci : columns.getOrDefault(t.name(), List.of())) {
                if (ExportExclusions.blindIndex(ci.name())) {
                    excluded.add(new ExcludedColumn(ci.name(), ci.type(), piiClass(ci.description()),
                            TenantExportExclusion.BLIND_INDEX, ExportExclusions.PLATFORM));
                    excludedCount++;
                    continue;
                }
                Excl e = out.get(ci.name());
                if (e != null) {
                    excluded.add(new ExcludedColumn(ci.name(), ci.type(), piiClass(ci.description()), e.reason(),
                            e.by()));
                    excludedCount++;
                    continue;
                }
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
            if (!cols.isEmpty() || !excluded.isEmpty()) {
                coverage.add(new TableCoverage(t.name(), t.hasId(), cols, excluded));
            }
        }
        coverage.sort(Comparator.comparing(TableCoverage::table));
        int omitted = protectedCount - contributed;
        List<String> names = java.util.stream.Stream.concat(declared.stream().map(Declared::name),
                excl.stream().map(Excl::by)).distinct().sorted().toList();
        return new Report(coverage.size(), protectedCount, contributed, omitted, excludedCount, omitted == 0, names,
                coverage, problems);
    }

    static String piiClass(String description) {
        if (description == null) {
            return null;
        }
        Matcher m = PII.matcher(description.strip());
        return m.matches() ? m.group(1) : null;
    }
}
