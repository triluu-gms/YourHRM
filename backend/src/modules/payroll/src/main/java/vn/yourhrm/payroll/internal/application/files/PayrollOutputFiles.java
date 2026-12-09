package vn.yourhrm.payroll.internal.application.files;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.bankfile.BankPaymentFileService;
import vn.yourhrm.payroll.internal.application.gl.GlExportService;
import vn.yourhrm.payroll.internal.application.pit.PitCertificateService;
import vn.yourhrm.payroll.internal.application.pit.PitDeclarationService;
import vn.yourhrm.payroll.internal.application.pit.PitFinalisationService;
import vn.yourhrm.payroll.internal.application.pit.PitQttService;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.files.OutputFileStore;
import vn.yourhrm.payroll.internal.infra.files.OutputFileStore.Row;
import vn.yourhrm.saas.api.OutputFileProvider;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Payroll's files in the SaaS output file centre (US-SAAS-052; BR-SAAS-059 / 060 / 062, BR-PAY-110 / 113 / 056 /
 * 059). The content and layout stay here: a download goes through the same services as Payroll's own endpoints
 * (bank file re-rendered from its sealed lines and audited, GL journal exported and marked EXPORTED, 05/KK and 05/QTT
 * XML built and validated by Payroll then by the centre against the published statutory template, the unsigned
 * e-PIT certificate PDF as a document link). Marking uploaded is recorded natively: a bank file becomes SENT
 * ({@code pay.run.pay}), an exported return SUBMITTED.
 */
@Component
class PayrollOutputFiles implements OutputFileProvider {

    static final String BANK = "BANK_PAYMENT_FILE";
    static final String GL = "GL_JOURNAL";
    static final String KK = "PIT_05KK_XML";
    static final String QTT = "PIT_05QTT_XML";
    static final String CERT = "PIT_CERTIFICATE_PDF";

    private final OutputFileStore store;
    private final RunAccess runs;
    private final AuthorizationService authz;
    private final BankPaymentFileService bankFiles;
    private final GlExportService gl;
    private final PitDeclarationService declarations;
    private final PitQttService qtt;
    private final PitFinalisationService finalisations;
    private final PitCertificateService certificates;

    PayrollOutputFiles(OutputFileStore store, RunAccess runs, AuthorizationService authz,
            BankPaymentFileService bankFiles, GlExportService gl, PitDeclarationService declarations,
            PitQttService qtt, PitFinalisationService finalisations, PitCertificateService certificates) {
        this.store = store;
        this.runs = runs;
        this.authz = authz;
        this.bankFiles = bankFiles;
        this.gl = gl;
        this.declarations = declarations;
        this.qtt = qtt;
        this.finalisations = finalisations;
        this.certificates = certificates;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<Kind> kinds() {
        return List.of(
                new Kind(BANK, "pay", "File chi lương ngân hàng", "Bank payment file", "BANK",
                        PayrollPermissions.BANKFILE_GENERATE, true, "BANK", null, true),
                new Kind(GL, "pay", "Bút toán lương (GL)", "Payroll GL journal", "GL", PayrollPermissions.GL_EXPORT,
                        false, "ACCOUNTING", null, false),
                new Kind(KK, "pay", "Tờ khai 05/KK-TNCN (XML)", "PIT return 05/KK (XML)", "TAX",
                        PayrollPermissions.PIT_DECLARATION, false, "ETAX", PitDeclarationService.FORM, false),
                new Kind(QTT, "pay", "Tờ khai quyết toán 05/QTT-TNCN (XML)", "PIT finalisation 05/QTT (XML)", "TAX",
                        PayrollPermissions.PIT_DECLARATION, false, "ETAX", PitQttService.FORM, true),
                new Kind(CERT, "pay", "Chứng từ khấu trừ thuế TNCN (PDF chưa ký)",
                        "e-PIT withholding certificate (unsigned PDF)", "TAX", PayrollPermissions.PIT_DECLARATION,
                        false, null, null, true));
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<OutputFile> list(Query q) {
        int limit = Math.max(1, q.limit());
        List<Row> rows = new ArrayList<>();
        if (q.wants(BANK)) {
            rows.addAll(store.bankFiles(q.legalEntityId(), q.periodFrom(), q.periodTo(), limit).stream()
                    .filter(r -> runs.can(PayrollPermissions.BANKFILE_GENERATE, r.legalEntityId(), r.payGroupId()))
                    .toList());
        }
        if (q.wants(GL)) {
            rows.addAll(store.glJournals(q.legalEntityId(), q.periodFrom(), q.periodTo(), limit).stream()
                    .filter(r -> runs.can(PayrollPermissions.GL_EXPORT, r.legalEntityId(), r.payGroupId())).toList());
        }
        if (q.wants(KK)) {
            rows.addAll(leVisible(store.pit05kk(q.legalEntityId(), q.periodFrom(), q.periodTo(), limit)));
        }
        if (q.wants(QTT)) {
            rows.addAll(leVisible(store.pit05qtt(q.legalEntityId(), q.periodFrom(), q.periodTo(), limit)));
        }
        if (q.wants(CERT)) {
            rows.addAll(leVisible(store.certificates(q.legalEntityId(), q.periodFrom(), q.periodTo(), limit)));
        }
        return rows.stream().map(r -> new OutputFile(r.kind(), r.id(), r.legalEntityId(), r.title(), r.period(),
                r.status(), r.generatedAt(), r.uploadedAt(), r.sha256(), r.rowCount(), r.reference())).toList();
    }

    private List<Row> leVisible(List<Row> rows) {
        return rows.stream().filter(r -> authz.can(PayrollPermissions.PIT_DECLARATION,
                new AuthorizationTarget.LegalEntity(r.legalEntityId()))).toList();
    }

    @Override
    public Content download(String kind, UUID id) {
        return switch (kind) {
            case BANK -> {
                BankPaymentFileService.FileDetail f = bankFiles.file(id);
                BankPaymentFileService.Download d = bankFiles.download(id);
                yield Content.of(d.fileName(), d.contentType(), d.content(), f.file().paymentDate(),
                        f.file().legalEntityId());
            }
            case GL -> {
                GlExportService.JournalDetail j = gl.journal(id);
                GlExportService.Export e = gl.export(id, "CSV");
                yield Content.of(e.fileName(), e.contentType(), e.content(), j.journal().periodMonth(),
                        j.journal().legalEntityId());
            }
            case KK -> {
                PitDeclarationService.DeclarationView d = declarations.get(id);
                PitDeclarationService.Export e = declarations.export(id);
                yield Content.of(e.fileName(), "application/xml", e.xml(), d.periodStart(), d.legalEntityId());
            }
            case QTT -> {
                PitFinalisationService.FinalisationView f = finalisations.get(id);
                PitQttService.Export e = qtt.export(id);
                yield Content.of(e.fileName(), "application/xml", e.xml(), LocalDate.of(f.taxYear(), 12, 31),
                        f.legalEntityId());
            }
            case CERT -> {
                PitCertificateService.CertificateView c = certificates.get(id);
                Documents.DownloadLink link = certificates.pdfLink(id);
                yield Content.link(link.fileName(), link.url(), null, c.legalEntityId());
            }
            default -> throw ApiException.notFound("output file kind", kind);
        };
    }

    @Override
    @PayTransactional
    public void markUploaded(String kind, UUID id, Upload upload) {
        switch (kind) {
            case BANK -> {
                bankFiles.file(id); // 404 when not visible
                bankFiles.markSent(id, store.bankFileVersion(id));
            }
            case KK -> declarations.submitted(id, upload.reference());
            case QTT -> qtt.submitted(id, upload.reference());
            case GL -> gl.journal(id); // exported when downloaded; the centre keeps the upload record
            case CERT -> certificates.get(id);
            default -> throw ApiException.notFound("output file kind", kind);
        }
    }
}
