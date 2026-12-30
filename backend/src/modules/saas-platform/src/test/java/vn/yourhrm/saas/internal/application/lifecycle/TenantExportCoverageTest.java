package vn.yourhrm.saas.internal.application.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.api.TenantExportExclusion;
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
        assertThat(r.protectedColumns()).isEqualTo(3);
        assertThat(r.omittedColumns()).isEqualTo(3);
        assertThat(r.excludedColumns()).isEqualTo(1);
        assertThat(r.complete()).isFalse();
        assertThat(r.coverage()).extracting(c -> c.table()).containsExactly("hr.no_id", "hr.person");
        assertThat(r.coverage().get(1).columns()).extracting(c -> c.piiClass()).containsExactly("P3", "P3");
        // SAAS-P2C-01: a blind index is excluded by the platform, not omitted
        assertThat(r.coverage().get(1).excluded()).extracting(c -> c.name() + "=" + c.reason() + "/" + c.declaredBy())
                .containsExactly("national_id_bidx=BLIND_INDEX/platform");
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
        assertThat(r.omittedColumns()).isEqualTo(1);
        assertThat(r.coverage().get(1).columns()).extracting(c -> c.name() + "=" + c.contributor())
                .containsExactly("national_id_enc=PersonExport", "tax_code=PersonExport");
        assertThat(r.problems()).extracting(Problem::problem).containsExactlyInAnyOrder("COLUMN_ALREADY_EXPORTED",
                "UNKNOWN_COLUMN", "COLUMN_ALSO_SUPPLIED_BY PersonExport", "TABLE_WITHOUT_ID", "TABLE_NOT_EXPORTED",
                "UNKNOWN_TABLE");
        assertThat(r.contributors()).containsExactly("Duplicate", "Ghost", "Job", "NoId", "PersonExport");
    }

    @Test
    void completeWhenEveryProtectedColumnIsSupplied() {
        Report r = TenantExportCoverage.of(List.of(TABLES.getFirst()), COLUMNS, List.of(new Declared("P", "hr.person",
                Set.of("national_id_enc", "tax_code"))));
        assertThat(r.complete()).isTrue();
        assertThat(r.omittedColumns()).isZero();
        assertThat(r.problems()).isEmpty();
    }

    @Test
    void aContributorMustNotSupplyABlindIndex() {
        Report r = TenantExportCoverage.of(List.of(TABLES.getFirst()), COLUMNS, List.of(new Declared("P", "hr.person",
                Set.of("national_id_enc", "national_id_bidx", "tax_code"))));
        assertThat(r.problems()).extracting(Problem::problem).containsExactly("EXCLUDED_AND_SUPPLIED BLIND_INDEX");
        assertThat(r.contributedColumns()).isEqualTo(2);
        assertThat(r.complete()).isTrue();
    }

    static final List<DataTable> SECRET_TABLES = List.of(
            new DataTable("rec.portal_signing_key", true, true, 1, true),
            new DataTable("pay.payslip_delivery_preference", true, true, 1, true),
            new DataTable("saas.job", false, true, 1, true));

    static final Map<String, List<ColumnInfo>> SECRET_COLUMNS = Map.of(
            "rec.portal_signing_key", List.of(
                    new ColumnInfo("id", "uuid", false, "pii:P0", true),
                    new ColumnInfo("wrapped_key", "bytea", false, "pii:P0 secret", false),
                    new ColumnInfo("passphrase", "text", true, "pii:P0", true),
                    new ColumnInfo("label", "text", true, "pii:P0", true)),
            "pay.payslip_delivery_preference", List.of(
                    new ColumnInfo("id", "uuid", false, "pii:P0", true),
                    new ColumnInfo("pdf_password_enc", "bytea", true, "pii:P3", false),
                    new ColumnInfo("password_set_at", "timestamptz", true, "pii:P0", true)),
            "saas.job", List.of(new ColumnInfo("payload", "text", true, null, true)));

    static final String REC = "vn.yourhrm.recruitment.internal.privacy.RecExclusions";
    static final String PAY = "vn.yourhrm.payroll.internal.application.privacy.PayExportContributors$Pref";

    @Test
    void declaredSecretsAreExcludedWhateverTheirTypeAndDoNotMakeTheExportIncomplete() {
        List<ExportExclusions.Excl> excl = new java.util.ArrayList<>();
        excl.addAll(ExportExclusions.ofExclusions(REC, Map.of(
                "rec.portal_signing_key.wrapped_key", TenantExportExclusion.SECURITY_SECRET,
                "rec.portal_signing_key.passphrase", TenantExportExclusion.SECURITY_SECRET)));
        excl.addAll(ExportExclusions.ofContributor(PAY, "pay.payslip_delivery_preference",
                Map.of("pdf_password_enc", TenantExportExclusion.SUBJECT_SECRET)));
        Report r = TenantExportCoverage.of(SECRET_TABLES, SECRET_COLUMNS, List.of(), excl);
        assertThat(r.problems()).isEmpty();
        assertThat(r.complete()).isTrue();
        assertThat(r.protectedColumns()).isZero();
        assertThat(r.excludedColumns()).isEqualTo(3);
        assertThat(r.coverage()).flatExtracting(t -> t.excluded().stream()
                .map(c -> t.table() + "." + c.name() + "=" + c.reason()).toList())
                .containsExactlyInAnyOrder("rec.portal_signing_key.wrapped_key=SECURITY_SECRET",
                        "rec.portal_signing_key.passphrase=SECURITY_SECRET",
                        "pay.payslip_delivery_preference.pdf_password_enc=SUBJECT_SECRET");
        // the export applies the same rule: the text secret is left out of the rows as well
        assertThat(ExportExclusions.forTable("rec.portal_signing_key",
                List.of("id", "wrapped_key", "passphrase", "label", "x_bidx"), excl))
                .containsOnlyKeys("wrapped_key", "passphrase", "x_bidx")
                .containsEntry("x_bidx", TenantExportExclusion.BLIND_INDEX);
    }

    @Test
    void exclusionMistakesAreReported() {
        List<ExportExclusions.Excl> excl = new java.util.ArrayList<>();
        excl.addAll(ExportExclusions.ofExclusions(REC, java.util.Collections.unmodifiableMap(new java.util.HashMap<>(
                Map.of("pay.payslip_delivery_preference.pdf_password_enc", TenantExportExclusion.SUBJECT_SECRET,
                        "rec.portal_signing_key.nope", TenantExportExclusion.SECURITY_SECRET,
                        "rec.ghost.x", TenantExportExclusion.SECURITY_SECRET,
                        "rec.portal_signing_key.label", TenantExportExclusion.BLIND_INDEX,
                        "wrapped_key", TenantExportExclusion.SECURITY_SECRET)))));
        java.util.Map<String, TenantExportExclusion> nullReason = new java.util.HashMap<>();
        nullReason.put("password_set_at", null);
        nullReason.put("rec.portal_signing_key.label", TenantExportExclusion.SECURITY_SECRET);
        excl.addAll(ExportExclusions.ofContributor(PAY, "pay.payslip_delivery_preference", nullReason));
        excl.addAll(ExportExclusions.ofExclusions("vn.yourhrm.saas.X",
                Map.of("saas.job.payload", TenantExportExclusion.SECURITY_SECRET)));
        Report r = TenantExportCoverage.of(SECRET_TABLES, SECRET_COLUMNS, List.of(
                new Declared(PAY, "pay.payslip_delivery_preference", Set.of("pdf_password_enc"))), excl);
        assertThat(r.problems()).extracting(Problem::problem).containsExactlyInAnyOrder(
                "TABLE_OF_ANOTHER_MODULE", "UNKNOWN_COLUMN", "UNKNOWN_TABLE", "BLIND_INDEX_ONLY_FOR_BIDX",
                "INVALID_COLUMN_NAME", "INVALID_REASON", "COLUMN_OF_ANOTHER_TABLE", "TABLE_NOT_EXPORTED");
    }

    @Test
    void anExcludedColumnThatIsAlsoSuppliedIsNeverWritten() {
        List<ExportExclusions.Excl> excl = ExportExclusions.ofContributor(PAY, "pay.payslip_delivery_preference",
                Map.of("pdf_password_enc", TenantExportExclusion.SUBJECT_SECRET));
        Report r = TenantExportCoverage.of(SECRET_TABLES, SECRET_COLUMNS, List.of(
                new Declared(PAY, "pay.payslip_delivery_preference", Set.of("pdf_password_enc"))), excl);
        assertThat(r.problems()).extracting(Problem::problem).containsExactly("EXCLUDED_AND_SUPPLIED " + PAY);
        assertThat(r.contributedColumns()).isZero();
        assertThat(r.excludedColumns()).isEqualTo(1);
    }

    @Test
    void theModuleOfADeclaringClass() {
        assertThat(ExportExclusions.moduleSchema(REC)).isEqualTo("rec");
        assertThat(ExportExclusions.moduleSchema("vn.yourhrm.people.X$$SpringCGLIB$$0")).isEqualTo("hr");
        assertThat(ExportExclusions.moduleSchema("vn.yourhrm.attendance.Y")).isEqualTo("att");
        assertThat(ExportExclusions.moduleSchema("vn.yourhrm.support.Z")).isNull();
        assertThat(ExportExclusions.moduleSchema("com.acme.Z")).isNull();
    }
}
