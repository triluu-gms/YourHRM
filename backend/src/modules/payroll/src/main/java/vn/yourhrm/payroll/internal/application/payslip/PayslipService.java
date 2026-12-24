package vn.yourhrm.payroll.internal.application.payslip;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.LeaveBalances;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipComposer;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipFields;
import vn.yourhrm.payroll.internal.domain.reversal.Reversals;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.NewPayslip;
import vn.yourhrm.payroll.internal.infra.payslip.PayslipStore.Payslip;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.EmployeeRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Payslips of approved runs (BR-PAY-100, US-PAY-093, decision P15-01/P15-02):
 * <ul>
 *   <li><b>Issue</b>: when a run becomes APPROVED (after commit) every employee result of the run (OK, WARNING,
 *       EXCEPTION) gets a PENDING payslip with its frozen bilingual content ({@link PayslipComposer}: lines, totals,
 *       year to date, leave balances from T&amp;A, loan balances from the ledger as of the approval), the template of
 *       its pay group and its publication time ({@link PayslipSettings}). Idempotent: a payslip of the same employee
 *       result is kept; after an unlock and a new approval the new result supersedes the published payslip (the
 *       PENDING one is withdrawn), and employees no longer in the run lose theirs (WITHDRAWN).</li>
 *   <li><b>Unlock</b>: PENDING payslips of the run are withdrawn; published ones stay visible until superseded.</li>
 *   <li><b>PDF</b>: rendered by Core's document service from the payslip template (unencrypted PDF/A, archived);
 *       a missing template leaves the payslip without PDF until it is generated again.</li>
 * </ul>
 * C&amp;B reads with {@code pay.payslip.view} and issues / renders with {@code pay.payslip.send} on the legal entity;
 * anything out of scope is not found.
 */
@Service
public class PayslipService {

    private static final Logger log = LoggerFactory.getLogger(PayslipService.class);
    private static final Set<String> PAYABLE = Set.of("OK", "WARNING", "EXCEPTION");
    private static final Set<String> ISSUABLE_RUN = Set.of(RunLifecycle.APPROVED, RunLifecycle.PAID,
            RunLifecycle.CLOSED);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    /** A payslip; {@code content} only on the single read. */
    public record PayslipView(UUID id, UUID runId, String runNo, String runType, UUID employmentId,
            String employeeNo, String fullName, UUID legalEntityId, LocalDate periodMonth, LocalDate payDate,
            String templateCode, String status, Instant publishAt, Instant publishedAt, Instant firstViewedAt,
            boolean needsPrint, Instant printedAt, UUID documentId, UUID supersedesId, Instant withdrawnAt,
            BigDecimal grossAmount, BigDecimal netAmount, boolean runReversed, PayslipContent content) {
    }

    /** What an issue did; {@code pdfFailed} = payslips still without PDF (e.g. no published template). */
    public record IssueSummary(UUID runId, int issued, int kept, int superseded, int withdrawn, int pdfGenerated,
            int pdfFailed) {
    }

    private final PayslipStore store;
    private final RunStore runs;
    private final PayslipSettings settings;
    private final RunAccess access;
    private final JsonMapper json;
    private final ObjectProvider<LeaveBalances> leave;
    private final ObjectProvider<DocumentGeneration> generation;
    private final ObjectProvider<Documents> documents;
    private final TransactionTemplate newTx;

    PayslipService(PayslipStore store, RunStore runs, PayslipSettings settings, RunAccess access,
            JsonMapper json, ObjectProvider<LeaveBalances> leave, ObjectProvider<DocumentGeneration> generation,
            ObjectProvider<Documents> documents, @Qualifier(PayDb.TX) PlatformTransactionManager payTm) {
        this.store = store;
        this.runs = runs;
        this.settings = settings;
        this.access = access;
        this.json = json;
        this.leave = leave;
        this.generation = generation;
        this.documents = documents;
        this.newTx = new TransactionTemplate(payTm);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ================================================================================================ issue

    /** After the approval committed (own Payroll transaction); failures are logged, C&amp;B can issue again. */
    void onApproved(UUID runId) {
        try {
            Counts c = newTx.execute(s -> issueRun(runs.run(runId, true).orElseThrow()));
            log.debug("Payslips of run {}: {}", runId, c);
        } catch (RuntimeException e) {
            log.warn("Payslips of run {} could not be issued; issue them again from the run", runId, e);
        }
    }

    /** After an unlock committed: PENDING payslips are withdrawn. */
    void onUnlocked(UUID runId) {
        try {
            newTx.executeWithoutResult(s -> store.currentOfRun(runId).stream()
                    .filter(p -> "PENDING".equals(p.status())).forEach(p -> store.status(p.id(), "WITHDRAWN")));
        } catch (RuntimeException e) {
            log.warn("Pending payslips of unlocked run {} could not be withdrawn", runId, e);
        }
    }

    /** C&amp;B: issues the payslips of an approved run (idempotent) and renders the missing PDFs. */
    public IssueSummary issue(UUID runId) {
        Counts c = newTx.execute(s -> {
            RunRow run = runs.run(runId, true).filter(r -> access.can(PayrollPermissions.PAYSLIP_SEND, r))
                    .orElseThrow(() -> ApiException.notFound("payroll run", runId));
            if (!ISSUABLE_RUN.contains(run.status()) || RunTypes.COMPARISON.equals(run.runType())) {
                throw ApiException.conflict("run-not-approved", "Payslips are issued for approved runs only");
            }
            if (Reversals.SUBTYPE.equals(run.subtypeCode())) {
                throw ApiException.conflict("reversal-no-payslip", "A reversal run has no payslips; the reversed"
                        + " run's payslips are labelled reversed");
            }
            return issueRun(run);
        });
        int[] pdf = renderMissing(runId);
        return new IssueSummary(runId, c.issued(), c.kept(), c.superseded(), c.withdrawn(), pdf[0], pdf[1]);
    }

    record Counts(int issued, int kept, int superseded, int withdrawn) {
    }

    Counts issueRun(RunRow run) {
        if (!ISSUABLE_RUN.contains(run.status()) || RunTypes.COMPARISON.equals(run.runType())
                || Reversals.SUBTYPE.equals(run.subtypeCode())) {      // PAY-P2-12: no payslip of a reversal run
            return new Counts(0, 0, 0, 0);
        }
        Map<UUID, Payslip> current = new HashMap<>();
        store.currentOfRun(run.id()).forEach(p -> current.put(p.employmentId(), p));
        LocalDate payDate = run.paymentDate() != null ? run.paymentDate()
                : store.payDate(run.payPeriodId()).orElse(null);
        String template = PayslipDocuments.template(store.templateCode(run.payGroupId()).orElse(null));
        Instant publishAt = settings.publishAt(run.legalEntityId(), payDate != null ? payDate
                : run.periodMonth().plusMonths(1));
        int issued = 0;
        int kept = 0;
        int superseded = 0;
        int withdrawn = 0;
        Set<UUID> paid = new java.util.HashSet<>();
        for (EmployeeRow e : runs.employees(run.id(), null)) {
            if (!PAYABLE.contains(e.status())) {
                continue;
            }
            paid.add(e.employmentId());
            Payslip old = current.get(e.employmentId());
            if (old != null && old.runEmployeeId().equals(e.id())) {
                kept++;
                continue;
            }
            PayslipContent content = compose(run, e, payDate);
            String text = json.writeValueAsString(content);
            UUID supersedes = null;
            if (old != null) {
                if ("PUBLISHED".equals(old.status())) {
                    store.status(old.id(), "SUPERSEDED");
                    supersedes = old.id();
                    superseded++;
                } else {
                    store.status(old.id(), "WITHDRAWN");
                    withdrawn++;
                }
            }
            store.insert(new NewPayslip(PayslipStore.newId(), run.id(), e.id(), e.employmentId(), e.personId(),
                    run.periodMonth(), run.legalEntityId(), run.payGroupId(), run.runType(), payDate, template, text,
                    sha256(text), publishAt, supersedes));
            issued++;
        }
        for (Payslip old : current.values()) {
            if (!paid.contains(old.employmentId())) {
                store.status(old.id(), "WITHDRAWN");
                withdrawn++;
            }
        }
        return new Counts(issued, kept, superseded, withdrawn);
    }

    PayslipContent compose(RunRow run, EmployeeRow e, LocalDate payDate) {
        LocalDate taxMonth = run.taxMonth() != null ? run.taxMonth() : run.periodMonth();
        Map<String, BigDecimal> ytd = store.ytd(e.employmentId(), taxMonth.getYear(), taxMonth);
        BigDecimal insurance = sum(ytd, "SI_EE").add(sum(ytd, "HI_EE")).add(sum(ytd, "UI_EE"));
        PayslipContent.Ytd y = new PayslipContent.Ytd(taxMonth.getYear(), sum(ytd, "GROSS"), sum(ytd, "TAXABLE"),
                insurance, sum(ytd, "PIT_WITHHELD"), sum(ytd, "NET"));
        return PayslipComposer.compose(
                new PayslipContent.Header(e.employeeNo(), e.fullName(), run.periodMonth(), payDate, run.runNo(),
                        run.runType(), "VND", null),
                store.lines(run.id(), run.periodMonth(), e.id()),
                new PayslipComposer.RunAmounts(e.gross(), e.pit(), e.net()), y, leave(e.employmentId()),
                store.loans(e.employmentId(), run.id(), run.approvedAt() != null ? run.approvedAt() : Instant.now()));
    }

    /**
     * The leave balances T&amp;A reports for the employment now: the ledger balance minus pending requests, the same
     * figure as the leave request check (FE-BUG-033; it used to be the termination-settlement projection, which counts
     * entitlement not accrued yet). None when T&amp;A cannot tell.
     */
    private List<PayslipContent.Leave> leave(UUID employmentId) {
        LeaveBalances t = leave.getIfAvailable();
        if (t == null) {
            return List.of();
        }
        try {
            List<PayslipContent.Leave> out = new ArrayList<>();
            for (LeaveBalances.Balance b : t.ledgerBalances(employmentId, null)) {
                if (b.available() != null) {
                    out.add(new PayslipContent.Leave(b.leaveTypeCode(), b.leaveYear(), b.available(), b.nameVi(),
                            b.nameEn()));
                }
            }
            return out;
        } catch (RuntimeException ex) {
            log.debug("No leave balances for employment {}: {}", employmentId, ex.getMessage());
            return List.of();
        }
    }

    // ================================================================================================== PDF

    /** Renders the PDF of every current payslip of the run that has none; returns {generated, failed}. */
    int[] renderMissing(UUID runId) {
        List<Payslip> missing = newTx.execute(s -> store.currentOfRun(runId).stream()
                .filter(p -> p.documentId() == null).toList());
        int ok = 0;
        int failed = 0;
        for (Payslip p : missing) {
            if (render(p.id())) {
                ok++;
            } else {
                failed++;
            }
        }
        return new int[] {ok, failed};
    }

    /** Renders one payslip's PDF through Core (its own transaction there); false when it could not. */
    boolean render(UUID payslipId) {
        DocumentGeneration g = generation.getIfAvailable();
        if (g == null) {
            return false;
        }
        try {
            Payslip p = newTx.execute(s -> store.find(payslipId, false).orElseThrow());
            if (p.documentId() != null) {
                return true;
            }
            PayslipContent c = content(p);
            DocumentGeneration.Generated doc = g.generate(new DocumentGeneration.GenerateRequest(p.templateCode(),
                    p.legalEntityId(), p.id(), p.personId(), "Phiếu lương " + MONTH.format(p.periodMonth()) + " - "
                            + (p.employeeNo() == null ? "" : p.employeeNo()),
                    p.payDate(), PayslipFields.values(c)));
            newTx.executeWithoutResult(s -> store.document(payslipId, doc.documentId(), null));
            return true;
        } catch (RuntimeException e) {
            log.info("The PDF of payslip {} could not be rendered: {}", payslipId, e.getMessage());
            return false;
        }
    }

    // ================================================================================================ reads

    @PayTransactional(readOnly = true)
    public List<PayslipView> list(UUID runId) {
        RunRow run = runs.run(runId, false).filter(r -> access.can(PayrollPermissions.PAYSLIP_VIEW, r))
                .orElseThrow(() -> ApiException.notFound("payroll run", runId));
        return store.ofRun(run.id()).stream().map(p -> view(p, false)).toList();
    }

    @PayTransactional(readOnly = true)
    public PayslipView get(UUID id) {
        return view(visible(id, PayrollPermissions.PAYSLIP_VIEW), true);
    }

    /** A short-lived link to the payslip's PDF (Core re-checks {@code pay.payslip.view} on the employee). */
    @PayTransactional(readOnly = true)
    public Documents.DownloadLink pdfLink(UUID id) {
        return link(visible(id, PayrollPermissions.PAYSLIP_VIEW));
    }

    Documents.DownloadLink link(Payslip p) {
        if (p.documentId() == null) {
            throw ApiException.conflict("payslip-pdf-missing",
                    "The payslip's PDF has not been rendered yet (is a payslip template published?)");
        }
        return documents.getObject().downloadLink(p.documentId(), null);
    }

    Payslip visible(UUID id, String permission) {
        return store.find(id, false).filter(p -> access.can(permission, p.legalEntityId(), p.payGroupId()))
                .orElseThrow(() -> ApiException.notFound("payslip", id));
    }

    PayslipContent content(Payslip p) {
        return json.readValue(p.contentJson(), PayslipContent.class);
    }

    /**
     * The payslip; lists leave the content out but keep its gross and net (FE-BUG-018: the ESS list shows the net of
     * each payslip), read from the stored content's totals.
     */
    PayslipView view(Payslip p, boolean withContent) {
        PayslipContent content = withContent ? content(p) : null;
        BigDecimal gross;
        BigDecimal net;
        if (content != null) {
            gross = content.totals() == null ? null : content.totals().gross();
            net = content.totals() == null ? null : content.totals().net();
        } else {
            JsonNode totals = p.contentJson() == null ? null : json.readTree(p.contentJson()).path("totals");
            gross = decimal(totals, "gross");
            net = decimal(totals, "net");
        }
        return new PayslipView(p.id(), p.runId(), p.runNo(), p.runType(), p.employmentId(), p.employeeNo(),
                p.fullName(), p.legalEntityId(), p.periodMonth(), p.payDate(), p.templateCode(), p.status(),
                p.publishAt(), p.publishedAt(), p.firstViewedAt(), p.needsPrint(), p.printedAt(), p.documentId(),
                p.supersedesId(), p.withdrawnAt(), gross, net, p.runReversed(), content);
    }

    private static BigDecimal decimal(JsonNode totals, String field) {
        if (totals == null) {
            return null;
        }
        JsonNode v = totals.path(field);
        return v.isNumber() ? v.decimalValue() : v.isString() ? new BigDecimal(v.asString()) : null;
    }

    private static BigDecimal sum(Map<String, BigDecimal> m, String code) {
        BigDecimal v = m.get(code);
        return v == null ? BigDecimal.ZERO : v;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
