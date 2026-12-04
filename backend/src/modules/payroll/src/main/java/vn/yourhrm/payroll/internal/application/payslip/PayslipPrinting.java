package vn.yourhrm.payroll.internal.application.payslip;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPdf;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPrintStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipPrintStore.Batch;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Printed payslips (US-PAY-097, BR-PAY-103, decision P15-05) for the employees who cannot receive them electronically
 * (R3-05): the payslips of a run marked {@code needs_print} (automatically when no user account is linked at
 * publication, or by C&B), published and not yet printed, are rendered when missing and merged into <b>one unencrypted
 * PDF per pay group</b>, stored as a Core document {@code PAY_PAYSLIP_PRINT} owned by the batch (legal entity scope,
 * {@code pay.payslip.print}). Each payslip gets a PRINT delivery and {@code printed_at}; each batch is audited.
 */
@Service
public class PayslipPrinting {

    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");
    static final List<String> PRINTABLE = List.of("PUBLISHED");

    public record BatchView(UUID id, UUID runId, UUID legalEntityId, UUID payGroupId, int batchNo, int payslipCount,
            UUID documentId, String documentSha256, Instant createdAt) {
    }

    private final PayslipStore payslips;
    private final PayslipPrintStore batches;
    private final PayslipService service;
    private final RunStore runs;
    private final AuthorizationService authz;
    private final ObjectProvider<Documents> documents;
    private final ObjectProvider<AuditLog> audit;
    private final TransactionTemplate tx;

    PayslipPrinting(PayslipStore payslips, PayslipPrintStore batches, PayslipService service, RunStore runs,
            AuthorizationService authz, ObjectProvider<Documents> documents, ObjectProvider<AuditLog> audit,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.payslips = payslips;
        this.batches = batches;
        this.service = service;
        this.runs = runs;
        this.authz = authz;
        this.documents = documents;
        this.audit = audit;
        this.tx = new TransactionTemplate(payTm);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** The payslips of the run to be printed (published, marked, not yet printed). */
    @PayTransactional(readOnly = true)
    public List<PayslipService.PayslipView> toPrint(UUID runId) {
        RunRow run = run(runId);
        return pending(run.id()).stream().map(p -> service.view(p, false)).toList();
    }

    /** C&B marks (or unmarks) a payslip to be printed, e.g. an employee without e-mail who has a user account. */
    @PayTransactional
    public PayslipService.PayslipView mark(UUID payslipId, boolean needsPrint) {
        Payslip p = service.visible(payslipId, PayrollPermissions.PAYSLIP_PRINT);
        if (!List.of("PENDING", "PUBLISHED").contains(p.status())) {
            throw ApiException.conflict("payslip-not-printable", "The payslip is " + p.status());
        }
        payslips.needsPrint(p.id(), needsPrint);
        return service.view(payslips.find(p.id(), false).orElseThrow(), false);
    }

    /** Creates the print batches of the run: one merged PDF per pay group of the payslips to print. */
    public List<BatchView> print(UUID runId) {
        List<Payslip> todo = tx.execute(s -> pending(run(runId).id()));
        if (todo.isEmpty()) {
            throw ApiException.unprocessable("nothing-to-print", "No payslip of the run is waiting to be printed");
        }
        for (Payslip p : todo) {
            if (p.documentId() == null && !service.render(p.id())) {
                throw ApiException.conflict("payslip-pdf-missing",
                        "A payslip's PDF could not be rendered (is a payslip template published?)");
            }
        }
        List<Payslip> ready = tx.execute(s -> todo.stream().map(p -> payslips.find(p.id(), false).orElseThrow())
                .toList());
        Map<UUID, List<Payslip>> byGroup = new LinkedHashMap<>();
        for (Payslip p : ready) {
            byGroup.computeIfAbsent(p.payGroupId(), g -> new ArrayList<>()).add(p);
        }
        Documents docs = documents.getObject();
        List<BatchView> out = new ArrayList<>();
        for (Map.Entry<UUID, List<Payslip>> e : byGroup.entrySet()) {
            List<Payslip> group = e.getValue();
            Payslip first = group.get(0);
            List<byte[]> parts = group.stream().map(p -> docs.content(p.documentId(), 1)).toList();
            byte[] merged = PayslipPdf.merge(parts);
            UUID batchId = vn.yourhrm.shared.common.id.Ids.newId();
            String fileName = "phieu-luong-in-" + MONTH.format(first.periodMonth()) + "-" + first.runNo() + ".pdf";
            Documents.DocumentView doc = docs.storeProduced(new Documents.Upload(PayslipDocuments.PRINT_DOC, batchId,
                    first.legalEntityId(), null, "Phiếu lương in " + MONTH.format(first.periodMonth()) + " - "
                            + first.runNo(), null, fileName, "application/pdf", merged));
            String sha = PayslipDelivery.sha256(merged);
            Batch b = tx.execute(s -> {
                Batch created = batches.insert(batchId, first.runId(), first.legalEntityId(), e.getKey(), group.size(),
                        doc.id(), sha);
                for (Payslip p : group) {
                    payslips.printed(p.id());
                    batches.printed(p.id(), batchId);
                }
                AuditLog a = audit.getIfAvailable();
                if (a != null) {
                    a.record(new AuditLog.BusinessAction("PAYSLIP_PRINT", "pay", "payslip_print_batch", batchId,
                            first.legalEntityId(), Map.of("runId", first.runId().toString(), "payGroupId",
                                    e.getKey().toString(), "payslips", String.valueOf(group.size()), "documentId",
                                    doc.id().toString(), "sha256", sha)));
                }
                return created;
            });
            out.add(view(b));
        }
        return out;
    }

    @PayTransactional(readOnly = true)
    public List<BatchView> batches(UUID runId) {
        return batches.ofRun(run(runId).id()).stream().map(PayslipPrinting::view).toList();
    }

    /** A short-lived link to the batch's PDF (Core re-checks {@code pay.payslip.print} on the legal entity). */
    @PayTransactional(readOnly = true)
    public Documents.DownloadLink pdf(UUID batchId) {
        Batch b = batch(batchId).orElseThrow(() -> ApiException.notFound("print batch", batchId));
        return documents.getObject().downloadLink(b.documentId(), null);
    }

    /** The batch, if the caller holds {@code pay.payslip.print} on its legal entity (document owner resolution). */
    @PayTransactional(readOnly = true)
    public java.util.Optional<Batch> batch(UUID batchId) {
        return batches.find(batchId).filter(b -> can(b.legalEntityId()));
    }

    List<Payslip> pending(UUID runId) {
        return payslips.ofRun(runId).stream()
                .filter(p -> PRINTABLE.contains(p.status()) && p.needsPrint() && p.printedAt() == null).toList();
    }

    RunRow run(UUID runId) {
        return runs.run(runId, false).filter(r -> can(r.legalEntityId()))
                .orElseThrow(() -> ApiException.notFound("payroll run", runId));
    }

    private boolean can(UUID legalEntityId) {
        return authz.can(PayrollPermissions.PAYSLIP_PRINT, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    static BatchView view(Batch b) {
        return new BatchView(b.id(), b.runId(), b.legalEntityId(), b.payGroupId(), b.batchNo(), b.payslipCount(),
                b.documentId(), b.documentSha256(), b.createdAt());
    }
}
