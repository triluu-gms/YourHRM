package vn.yourhrm.payroll.internal.application.gl;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.costalloc.GlCostAllocation;
import vn.yourhrm.payroll.internal.application.i18n.PayrollLabels;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.Journal;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.JournalLine;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.gl.GlJournalStore;
import vn.yourhrm.payroll.internal.infra.gl.GlJournalStore.JournalRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The GL journal of an approved run and its Excel / CSV export for the customer's ERP (US-PAY-102, BR-PAY-113;
 * decision P16-02).
 *
 * <ul>
 * <li>The run's result lines (kind from the kernel, the employee's default cost centre and org unit) go through the
 * GL mappings of the run's legal entity in force on the posting date ({@link GlMappingService#buildJournal}, P13-04):
 * balanced per account and segment, with the employer and employee insurance, KPCĐ and PIT liabilities as their own
 * lines. Any unmapped component that must post refuses the journal (422 {@code gl-mapping-missing} with the list).</li>
 * <li>The posting date defaults to the last day of the run's period. Generating again cancels a GENERATED journal;
 * once a journal was EXPORTED (handed to the ERP) the run's journal can no longer be regenerated.</li>
 * <li>An export (CSV or XLSX) marks the journal EXPORTED with the file's SHA-256; generation and each export are
 * recorded in Core's audit against the run.</li>
 * </ul>
 * Permission {@code pay.gl.export} on the run's legal entity (hidden run = 404). The ERP API is P2.
 */
@Service
public class GlExportService {

    static final Set<String> RUN_STATUSES = Set.of("APPROVED", "PAID", "CLOSED");

    public record JournalView(UUID id, UUID runId, UUID legalEntityId, String journalNo, LocalDate postingDate,
            LocalDate periodMonth, String status, BigDecimal totalDebit, BigDecimal totalCredit, String exportFormat,
            Instant exportedAt, UUID exportedBy, Instant createdAt, int version) {
    }

    public record JournalDetail(JournalView journal, List<JournalLine> lines) {
    }

    public record Export(String fileName, String contentType, byte[] content) {
    }

    private final GlJournalStore store;
    private final GlMappingService mappings;
    private final RunAccess runs;
    private final ObjectProvider<AuditLog> audit;
    private final GlCostAllocation costAllocation;

    GlExportService(GlJournalStore store, GlMappingService mappings, RunAccess runs, ObjectProvider<AuditLog> audit,
            GlCostAllocation costAllocation) {
        this.costAllocation = costAllocation;
        this.store = store;
        this.mappings = mappings;
        this.runs = runs;
        this.audit = audit;
    }

    @PayTransactional
    public JournalDetail generate(UUID runId, LocalDate postingDate) {
        RunRow run = runs.visible(runId, PayrollPermissions.GL_EXPORT, true);
        if (!RUN_STATUSES.contains(run.status())) {
            throw ApiException.conflict("run-not-approved", "A GL journal is made for an approved run (it is "
                    + run.status() + ")");
        }
        if (store.journals(runId).stream().anyMatch(j -> "EXPORTED".equals(j.status()))) {
            throw ApiException.conflict("gl-journal-exported", "The run's journal was already exported to the ERP;"
                    + " post a correction there");
        }
        LocalDate posting = postingDate != null ? postingDate
                : run.periodMonth().withDayOfMonth(run.periodMonth().lengthOfMonth());
        // BR-PAY-114 (Dev1 pay-p2): an allocated run posts each cost line per cost centre / project share
        Journal j = mappings.buildJournal(run.legalEntityId(), posting,
                costAllocation.split(runId, store.resultLines(runId, run.periodMonth())));
        if (!j.unmapped().isEmpty()) {
            throw ApiException.unprocessable("gl-mapping-missing", j.unmapped().size() + " component(s) that post"
                    + " have no GL mapping for the legal entity on " + posting,
                    Map.of("unmapped", j.unmapped()));
        }
        if (!j.balanced()) {
            throw new IllegalStateException("Unbalanced GL journal of run " + runId);
        }
        store.cancelGenerated(runId);
        String no = run.runNo() + "-GL" + (store.count(runId) + 1);
        UUID id = store.insert(runId, run.legalEntityId(), no, posting, run.periodMonth(), j.totalDebit(),
                j.totalCredit(), j.lines());
        record(run, "GENERATE", Map.of("object", "gl_journal", "journalId", id.toString(), "journalNo", no,
                "lines", String.valueOf(j.lines().size())));
        return detail(store.journal(id, false).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public List<JournalView> journals(UUID runId) {
        runs.visible(runId, PayrollPermissions.GL_EXPORT, false);
        return store.journals(runId).stream().map(GlExportService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public JournalDetail journal(UUID id) {
        return detail(visible(id, false));
    }

    /** The journal as a CSV or XLSX file; marks it EXPORTED and audits the export. */
    @PayTransactional
    public Export export(UUID id, String format) {
        return export(id, format, null);
    }

    /**
     * {@code lang} null: the machine layout for the ERP import (column codes, plain amounts); {@code vi} / {@code en}:
     * the layout for people (US-PAY-114: translated headers, VND amounts {@code 18.450.000}).
     */
    @PayTransactional
    public Export export(UUID id, String format, String lang) {
        JournalRow j = visible(id, true);
        String f = format == null ? GlJournalFile.CSV : format.strip().toUpperCase(Locale.ROOT);
        if (!GlJournalFile.CSV.equals(f) && !GlJournalFile.XLSX.equals(f)) {
            throw ApiException.unprocessable("invalid-export-format", "The format is CSV or XLSX");
        }
        if ("CANCELLED".equals(j.status())) {
            throw ApiException.conflict("gl-journal-cancelled", "The journal was replaced by a later one");
        }
        String l = lang == null || lang.isBlank() ? null : PayrollLabels.EN.equalsIgnoreCase(lang.strip())
                ? PayrollLabels.EN : PayrollLabels.VI;
        List<JournalLine> lines = store.lines(id);
        List<String> columns = new java.util.ArrayList<>(l == null ? headers() : PayrollLabels.glColumns(l));
        if (lines.stream().anyMatch(x -> x.projectCode() != null)) {
            columns.add(PayrollLabels.glProjectColumn(l)); // BR-PAY-114 (Dev1 pay-p2)
        }
        byte[] content = GlJournalFile.write(f, columns, l != null, j.journalNo(), j.postingDate(), lines);
        store.exported(id, f, sha256(content));
        RunRow run = runs.visible(j.runId(), PayrollPermissions.GL_EXPORT, false);
        record(run, "EXPORT", Map.of("object", "gl_journal", "journalId", id.toString(), "format", f));
        return new Export(j.journalNo() + (GlJournalFile.XLSX.equals(f) ? ".xlsx" : ".csv"),
                GlJournalFile.XLSX.equals(f) ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                        : "text/csv; charset=UTF-8", content);
    }

    static List<String> headers() {
        return PayrollLabels.GL_COLUMNS;
    }

    private JournalRow visible(UUID id, boolean lock) {
        JournalRow j = store.journal(id, lock).orElseThrow(() -> ApiException.notFound("GL journal", id));
        try {
            runs.visible(j.runId(), PayrollPermissions.GL_EXPORT, false);
        } catch (ApiException e) {
            throw ApiException.notFound("GL journal", id);
        }
        return j;
    }

    private JournalDetail detail(JournalRow j) {
        return new JournalDetail(view(j), store.lines(j.id()));
    }

    private void record(RunRow run, String action, Map<String, String> details) {
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new AuditLog.BusinessAction(action, "pay", "payroll_run", run.id(), run.legalEntityId(),
                    details));
        }
    }

    private static JournalView view(JournalRow j) {
        return new JournalView(j.id(), j.runId(), j.legalEntityId(), j.journalNo(), j.postingDate(), j.periodMonth(),
                j.status(), j.totalDebit(), j.totalCredit(), j.exportFormat(), j.exportedAt(), j.exportedBy(),
                j.createdAt(), j.version());
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
