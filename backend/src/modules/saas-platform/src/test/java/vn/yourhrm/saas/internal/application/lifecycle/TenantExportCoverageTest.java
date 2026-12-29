package vn.yourhrm.saas.internal.application.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage.Declared;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage.Problem;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage.Report;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.DataTable;

/** BR-SAAS-018: the coverage of encrypted / pii:P3 columns by module export contributors. */
class TenantExportCoverageTest {

    static final List<DataTable> TABLES = List.of(
            new DataTable("hr.person", true, true, 1, true),
            new DataTable("hr.no_id", true, true, 1, false),
            new DataTable("saas.job", false, true, 1, true));

    static final Map<String, List<ColumnInfo>> COLUMNS = Map.of(
            "hr.person", List.of(
                    new ColumnInfo("id", "uuid", false, "pii:P0", true),
                    new ColumnInfo("full_name", "text", false, "pii:P1 name", true),
                    new ColumnInfo("national_id_enc", "bytea", true, "pii:P3 CCCD ciphertext", false),
                    new ColumnInfo("national_id_bidx", "bytea", true, null, false),
                    new ColumnInfo("tax_code", "text", true, "pii:P3 MST", false)),
            "hr.no_id", List.of(new ColumnInfo("secret_enc", "bytea", true, "pii:P3", false)));

    @Test
    void withoutContributorsEveryProtectedColumnIsOmitted() {
        Report r = TenantExportCoverage.of(TABLES, COLUMNS, List.of());
        assertThat(r.protectedColumns()).isEqualTo(4);
        assertThat(r.omittedColumns()).isEqualTo(4);
        assertThat(r.complete()).isFalse();
        assertThat(r.coverage()).extracting(c -> c.table()).containsExactly("hr.no_id", "hr.person");
        assertThat(r.coverage().get(1).columns()).extracting(c -> c.piiClass()).containsExactly("P3", null, "P3");
        assertThat(r.problems()).isEmpty();
    }

    @Test
    void aContributorCoversItsColumnsAndMistakesAreReported() {
        List<Declared> declared = List.of(
                new Declared("PersonExport", "hr.person", Set.of("national_id_enc", "tax_code", "nope", "full_name")),
                new Declared("Duplicate", "hr.person", Set.of("tax_code")),
                new Declared("NoId", "hr.no_id", Set.of("secret_enc")),
                new Declared("Job", "saas.job", Set.of("payload")),
                new Declared("Ghost", "hr.ghost", Set.of("x")));
        Report r = TenantExportCoverage.of(TABLES, COLUMNS, declared);
        assertThat(r.contributedColumns()).isEqualTo(2);
        assertThat(r.omittedColumns()).isEqualTo(2);
        assertThat(r.coverage().get(1).columns()).extracting(c -> c.name() + "=" + c.contributor())
                .containsExactly("national_id_enc=PersonExport", "national_id_bidx=null", "tax_code=PersonExport");
        assertThat(r.problems()).extracting(Problem::problem).containsExactlyInAnyOrder("COLUMN_ALREADY_EXPORTED",
                "UNKNOWN_COLUMN", "COLUMN_ALSO_SUPPLIED_BY PersonExport", "TABLE_WITHOUT_ID", "TABLE_NOT_EXPORTED",
                "UNKNOWN_TABLE");
        assertThat(r.contributors()).containsExactly("Duplicate", "Ghost", "Job", "NoId", "PersonExport");
    }

    @Test
    void completeWhenEveryProtectedColumnIsSupplied() {
        Report r = TenantExportCoverage.of(List.of(TABLES.getFirst()), COLUMNS, List.of(new Declared("P", "hr.person",
                Set.of("national_id_enc", "national_id_bidx", "tax_code"))));
        assertThat(r.complete()).isTrue();
        assertThat(r.omittedColumns()).isZero();
    }
}
