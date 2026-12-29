package vn.yourhrm.payroll.internal.application.bankfile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.LegalEntityBankAccounts;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayMasking;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileRenderer.RenderedFile;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileTemplateService.TemplateView;
import vn.yourhrm.payroll.internal.application.i18n.PayrollLabels;
import vn.yourhrm.payroll.internal.application.payment.PaymentMethodService;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.domain.bankfile.BankAccountMask;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileData;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Missing;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Plan;
import vn.yourhrm.payroll.internal.domain.bankfile.PaymentPlanner.Planned;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore.FileRow;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore.LineRow;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore.PayeeRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.people.api.PayeeBankAccounts;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The bank payment files of an approved run (US-PAY-100, BR-PAY-110; decision P16-01).
 *
 * <ul>
 * <li>One file per payer account and transfer scope: the pay group's payer account (or one given, an ACTIVE account
 * of the run's legal entity in Core), rendered with a template of the payer's bank (US-PAY-099). With one template of
 * scope BOTH all lines go in one file; with a second (interbank) template, same-bank and interbank (NAPAS / CITAD)
 * lines are split into two files.</li>
 * <li>Account numbers are read from People ({@link PayeeBankAccounts}) at generation, never from events; each line
 * stores the number sealed with the payee's subject key and only its last four digits in clear. The payer's number is
 * read from Core at each rendering and never stored. Screens get masked numbers only.</li>
 * <li>Only an APPROVED run gets files; generating again cancels the live (GENERATED) files and counts the generation;
 * once a file is marked SENT the run's files can no longer be regenerated. Generation and every download are recorded
 * in Core's audit against the run (BR-PAY-121).</li>
 * </ul>
 * Permission {@code pay.bankfile.generate} on the run's legal entity (hidden run = 404); marking a file sent
 * {@code pay.run.pay}.
 *
 * <p>Phase 2 (Dev4 pay-p2): the net is split over the People split accounts and the cash part of the employee's
 * payment method (BR-PAY-111, {@link PaymentPlanner}; cash parts become the run's cash pay list); each file's hash is
 * stored and checked at download, a regeneration needs a reason while live files exist and is refused once a file was
 * sent or a cash part paid, finance approval can be required before sending, and sending marks the lines SENT for the
 * bank status import (BR-PAY-112, {@link BankFileControlService}).
 */
@Service
public class BankPaymentFileService implements SettingCatalogue {

    static final String TRANSFER_RULES = "pay.bank_transfer_rules";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    /** @param reason why the run's files are generated again (required while live files exist, BR-PAY-112) */
    public record GenerateRequest(UUID templateId, UUID interbankTemplateId, UUID payerBankAccountId,
            LocalDate paymentDate, String reason) {

        public GenerateRequest(UUID templateId, UUID interbankTemplateId, UUID payerBankAccountId,
                LocalDate paymentDate) {
            this(templateId, interbankTemplateId, payerBankAccountId, paymentDate, null);
        }
    }

    public record FileView(UUID id, UUID runId, UUID legalEntityId, UUID payerBankAccountId, String payerAccountMasked,
            UUID templateId, String templateCode, int templateVersion, int fileSeq, String transferScope,
            LocalDate paymentDate, int lineCount, BigDecimal totalAmount, String status, int generationCount,
            java.time.Instant createdAt, java.time.Instant sentAt, java.time.Instant cancelledAt, int version,
            String fileSha256, java.time.Instant financeApprovedAt) {
    }

    public record LineView(int lineNo, String employeeNo, String payeeName, String bankCode, String branchCode,
            String accountNoMasked, BigDecimal amount, String currencyCode, String transferType) {
    }

    public record FileDetail(FileView file, List<LineView> lines) {
    }

    /**
     * @param skipped payees with a zero or negative net
     * @param cash    the cash parts of the generation (BR-PAY-111)
     */
    public record Generation(UUID runId, int generation, List<FileView> files, List<Missing> missing, int skipped,
            List<PaymentStore.CashRow> cash) {
    }

    public record Download(String fileName, String contentType, byte[] content) {
    }

    private final BankPaymentStore store;
    private final RunAccess runs;
    private final PayGroupStore groups;
    private final BankFileTemplateService templates;
    private final PayPiiCipher cipher;
    private final ObjectProvider<PayeeBankAccounts> payees;
    private final ObjectProvider<LegalEntityBankAccounts> payerAccounts;
    private final ObjectProvider<Settings> settings;
    private final ObjectProvider<AuditLog> audit;
    private final PayMasking masking;
    private final BankFileControlService control;
    private final PaymentMethodService methods;
    private final PaymentStore payments;

    BankPaymentFileService(BankPaymentStore store, RunAccess runs, PayGroupStore groups,
            BankFileTemplateService templates, PayPiiCipher cipher, ObjectProvider<PayeeBankAccounts> payees,
            ObjectProvider<LegalEntityBankAccounts> payerAccounts, ObjectProvider<Settings> settings,
            ObjectProvider<AuditLog> audit, PayMasking masking, BankFileControlService control,
            PaymentMethodService methods, PaymentStore payments) {
        this.masking = masking;
        this.control = control;
        this.methods = methods;
        this.payments = payments;
        this.store = store;
        this.runs = runs;
        this.groups = groups;
        this.templates = templates;
        this.cipher = cipher;
        this.payees = payees;
        this.payerAccounts = payerAccounts;
        this.settings = settings;
        this.audit = audit;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(TRANSFER_RULES, "JSON", List.of(), Map.of(),
                Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                "Quy tắc chuyển khoản liên ngân hàng của file lương, ví dụ {\"citadFromAmount\": 500000000}: từ số"
                        + " tiền này đi CITAD, dưới đó NAPAS (trống = luôn NAPAS)",
                "Interbank transfer rule of salary files, e.g. {\"citadFromAmount\": 500000000}: CITAD from this"
                        + " amount, NAPAS below (empty = always NAPAS)"));
    }

    // ============================================================================================ generate

    @PayTransactional
    public Generation generate(UUID runId, GenerateRequest req) {
        RunRow run = runs.visible(runId, PayrollPermissions.BANKFILE_GENERATE, true);
        if (!"APPROVED".equals(run.status())) {
            throw ApiException.conflict("run-not-approved", "Bank files are made for an APPROVED run (it is "
                    + run.status() + ")");
        }
        List<FileRow> existing = store.files(runId);
        if (existing.stream().anyMatch(f -> SENT_OR_LATER.contains(f.status()))) {
            throw ApiException.conflict("bank-file-sent", "A file of the run was already sent to the bank; it can no"
                    + " longer be regenerated");
        }
        if (payments.anyCashPaid(runId)) {
            throw ApiException.conflict("cash-paid", "A cash part of the run was already paid; the run's payments can"
                    + " no longer be regenerated");
        }
        GenerateRequest r = req == null ? new GenerateRequest(null, null, null, null) : req;
        List<FileRow> live = existing.stream().filter(f -> "GENERATED".equals(f.status())
                || "FINANCE_APPROVED".equals(f.status())).toList();
        String reason = r.reason() == null || r.reason().isBlank() ? null : r.reason().strip();
        if (!live.isEmpty() && reason == null) {
            throw ApiException.unprocessable("regeneration-reason-required", "The run already has bank files: give"
                    + " the reason to generate them again");
        }
        if (r.templateId() == null) {
            throw ApiException.unprocessable("bank-file-template-required", "A bank file template is required");
        }
        UUID payerId = r.payerBankAccountId() != null ? r.payerBankAccountId()
                : groups.group(run.payGroupId()).map(g -> g.spec().payerBankAccountId()).orElse(null);
        if (payerId == null) {
            throw ApiException.unprocessable("payer-account-required", "The pay group has no payer bank account;"
                    + " give one");
        }
        LegalEntityBankAccounts.BankAccount payer = payer(payerId, run.legalEntityId());
        TemplateView main = activeTemplate(r.templateId(), payer.bankCode());
        TemplateView interbank = r.interbankTemplateId() == null ? null
                : activeTemplate(r.interbankTemplateId(), payer.bankCode());
        if (interbank == null && !PaymentPlanner.BOTH.equals(main.transferScope())) {
            throw ApiException.unprocessable("bank-file-template-scope", "Template " + main.code() + " carries only "
                    + main.transferScope() + " transfers: give an interbank template too");
        }
        if (interbank != null && (PaymentPlanner.INTERBANK.equals(main.transferScope())
                || PaymentPlanner.SAME_BANK.equals(interbank.transferScope()))) {
            throw ApiException.unprocessable("bank-file-template-scope", "The first template carries the same-bank"
                    + " transfers, the second the interbank ones");
        }
        LocalDate paymentDate = r.paymentDate() != null ? r.paymentDate()
                : run.paymentDate() != null ? run.paymentDate() : LocalDate.now(VN);

        PayeeBankAccounts people = payees.getIfAvailable();
        List<PayeeRow> payeeRows = store.payees(runId);
        Map<UUID, PaymentPlanner.Cash> cashRules = methods.cashRules(
                payeeRows.stream().map(PayeeRow::employmentId).toList(), paymentDate);
        List<PaymentPlanner.Payee> list = new ArrayList<>();
        for (PayeeRow p : payeeRows) {
            List<PaymentPlanner.Account> accounts = List.of();
            if (people != null && p.net() != null && p.net().signum() > 0) {
                accounts = people.activeAccounts(p.personId(), paymentDate).stream()
                        .map(a -> new PaymentPlanner.Account(a.bankCode(), a.branchCode(), a.accountNo(),
                                a.holderName(), a.currencyCode(), a.splitType(), a.splitValue()))
                        .toList();
            }
            list.add(new PaymentPlanner.Payee(p.runEmployeeId(), p.employmentId(), p.personId(), p.employeeNo(),
                    p.fullName(), p.net(), accounts, cashRules.get(p.employmentId())));
        }
        Plan plan = PaymentPlanner.plan(list, payer.bankCode(), "VND", citadFrom(run.legalEntityId(), paymentDate));
        if (plan.lines().isEmpty() && plan.cash().isEmpty()) {
            throw ApiException.unprocessable("bank-file-empty", "No employee of the run can be paid by transfer ("
                    + plan.missing().size() + " without a salary account)");
        }
        String payerNo = plan.lines().isEmpty() ? null : payerNumber(payerId);

        store.cancelGenerated(runId);
        control.cancelled(live, reason);
        payments.cancelPendingCash(runId);
        int generation = store.generations(runId) + 1;
        int seq = store.maxFileSeq(runId);
        Map<String, TemplateView> byScope = new LinkedHashMap<>();
        if (interbank == null) {
            byScope.put(PaymentPlanner.BOTH, main);
        } else {
            byScope.put(PaymentPlanner.SAME_BANK, main);
            byScope.put(PaymentPlanner.INTERBANK, interbank);
        }
        List<FileView> files = new ArrayList<>();
        UUID tenant = TenantContext.current().tenantId();
        for (Map.Entry<String, TemplateView> e : byScope.entrySet()) {
            List<Planned> lines = plan.scope(e.getKey());
            if (lines.isEmpty()) {
                continue;
            }
            TemplateView t = e.getValue();
            BankFileData data = data(run, payer, payerNo, paymentDate, lines);
            // fails (422) before anything is stored when a value does not fit; its hash is the file's (BR-PAY-112)
            RenderedFile rendered = templates.render(t.id(), data);
            UUID fileId = store.insertFile(new BankPaymentStore.NewFile(runId, run.legalEntityId(), payerId, t.id(),
                    t.code(), t.templateVersion(), ++seq, e.getKey(), paymentDate, lines.size(), data.total(),
                    generation));
            int no = 0;
            for (Planned l : lines) {
                PayPiiCipher.Sealed sealed = cipher.encrypt(PayPiiCipher.Subject.person(tenant, l.personId()),
                        ACCOUNT_COLUMN, l.accountNo());
                store.insertLine(fileId, ++no, l.runEmployeeId(), l.employmentId(), l.personId(), l.employeeNo(),
                        l.payeeName(), l.bankCode(), l.branchCode(), sealed.ciphertext(), sealed.keyVersion(),
                        BankAccountMask.last4(l.accountNo()), l.amount(), l.currencyCode(), l.transferType());
            }
            control.generated(fileId, runId, rendered.content(), generation, reason);
            files.add(view(store.file(fileId, false).orElseThrow(), payer));
        }
        for (PaymentPlanner.CashLine c : plan.cash()) {
            payments.insertCash(runId, generation, c.runEmployeeId(), c.employmentId(), c.personId(),
                    c.employeeNo(), c.payeeName(), c.amount(), c.currencyCode());
        }
        record(run, "GENERATE", Map.of("object", "bank_payment_file", "generation", String.valueOf(generation),
                "files", String.valueOf(files.size()), "lines", String.valueOf(plan.lines().size()),
                "missingAccounts", String.valueOf(plan.missing().size()),
                "cashLines", String.valueOf(plan.cash().size())));
        return new Generation(runId, generation, files, plan.missing(), plan.skipped(),
                payments.cash(runId, true).stream().filter(c -> c.generation() == generation).toList());
    }

    static final String ACCOUNT_COLUMN = "bank_payment_line.account_no";

    /** Statuses after which a run's files can no longer be regenerated. */
    static final Set<String> SENT_OR_LATER = Set.of("SENT", "CONFIRMED", "PARTIALLY_REJECTED");

    // ============================================================================================ read

    @PayTransactional(readOnly = true)
    public List<FileView> files(UUID runId) {
        RunRow run = runs.visible(runId, PayrollPermissions.BANKFILE_GENERATE, false);
        Map<UUID, LegalEntityBankAccounts.BankAccount> payers = new LinkedHashMap<>();
        return store.files(run.id()).stream()
                .map(f -> view(f, payers.computeIfAbsent(f.payerBankAccountId(), this::payerOrNull))).toList();
    }

    @PayTransactional(readOnly = true)
    public FileDetail file(UUID fileId) {
        FileRow f = visibleFile(fileId, PayrollPermissions.BANKFILE_GENERATE, false);
        List<LineView> lines = store.lines(fileId).stream().map(l -> new LineView(l.lineNo(), l.employeeNo(),
                l.payeeName(), l.bankCode(), l.branchCode(), "****" + l.accountNoLast4(), l.amount(),
                l.currencyCode(), l.transferType())).toList();
        // US-PAY-110: per-employee amounts of a payment file are pay data: the view is a sensitive read
        masking.recordRead(PayrollPermissions.BANKFILE_GENERATE, "bank_payment_file", f.id(), f.legalEntityId());
        return new FileDetail(view(f, payerOrNull(f.payerBankAccountId())), lines);
    }

    /**
     * The file rendered again from its stored lines with the template version it was made with; audited, and checked
     * against the hash stored at generation (BR-PAY-112).
     */
    @PayTransactional
    public Download download(UUID fileId) {
        FileRow f = visibleFile(fileId, PayrollPermissions.BANKFILE_GENERATE, false);
        if ("CANCELLED".equals(f.status())) {
            throw ApiException.conflict("bank-file-cancelled", "The file was replaced by a later generation");
        }
        RunRow run = runs.visible(f.runId(), PayrollPermissions.BANKFILE_GENERATE, false);
        LegalEntityBankAccounts.BankAccount payer = payerOrNull(f.payerBankAccountId());
        if (payer == null) {
            throw ApiException.conflict("payer-account-unavailable", "The payer bank account no longer exists");
        }
        UUID tenant = TenantContext.current().tenantId();
        List<Planned> lines = new ArrayList<>();
        for (LineRow l : store.lines(fileId)) {
            String accountNo = cipher.decrypt(PayPiiCipher.Subject.person(tenant, l.personId()), ACCOUNT_COLUMN,
                    l.accountNoEnc(), l.keyVersion() == null ? 1 : l.keyVersion());
            lines.add(new Planned(l.runEmployeeId(), l.employmentId(), l.personId(), l.employeeNo(), l.payeeName(),
                    l.bankCode(), l.branchCode(), accountNo, l.amount(), l.currencyCode(), l.transferType()));
        }
        BankFileData data = data(run, payer, payerNumber(f.payerBankAccountId()), f.paymentDate(), lines);
        RenderedFile rendered = templates.render(f.templateId(), data);
        control.verify(f, rendered.content());
        record(run, "DOWNLOAD", Map.of("object", "bank_payment_file", "fileId", f.id().toString(),
                "lines", String.valueOf(lines.size())));
        return new Download("%s_%s_%d.%s".formatted(f.templateCode(), run.runNo(), f.fileSeq(), rendered.extension()),
                rendered.contentType(), rendered.content());
    }

    /**
     * Finance uploaded the file to internet banking: GENERATED (or FINANCE_APPROVED when the tenant requires the
     * approval) → SENT, its lines SENT (BR-PAY-112: the bank's results are then imported).
     */
    @PayTransactional
    public FileView markSent(UUID fileId, Integer version) {
        FileRow f = visibleFile(fileId, PayrollPermissions.RUN_PAY, true);
        if (!"GENERATED".equals(f.status()) && !"FINANCE_APPROVED".equals(f.status())) {
            throw ApiException.conflict("bank-file-not-generated", "Only a GENERATED file can be marked sent (it is "
                    + f.status() + ")");
        }
        control.beforeSent(f);
        if (version == null || !store.markSent(fileId, version)) {
            throw ApiException.conflict("stale-version", "The file was changed by someone else; reload it");
        }
        control.sent(f);
        return view(store.file(fileId, false).orElseThrow(), payerOrNull(f.payerBankAccountId()));
    }

    // ============================================================================================ helpers

    private FileRow visibleFile(UUID fileId, String permission, boolean lock) {
        FileRow f = store.file(fileId, lock).orElseThrow(() -> ApiException.notFound("bank payment file", fileId));
        if (f.runId() == null) {
            throw ApiException.notFound("bank payment file", fileId);
        }
        try {
            runs.visible(f.runId(), permission, false);
        } catch (ApiException e) {
            throw ApiException.notFound("bank payment file", fileId);
        }
        return f;
    }

    private BankFileData data(RunRow run, LegalEntityBankAccounts.BankAccount payer, String payerNo,
            LocalDate paymentDate, List<Planned> lines) {
        // US-PAY-114: Vietnamese for VN banks; the template's diacritics rule strips it when the bank needs ASCII
        String description = PayrollLabels.bankDescription(run.periodMonth(), PayrollLabels.VI);
        List<BankFileData.Line> out = new ArrayList<>();
        int no = 0;
        for (Planned l : lines) {
            out.add(new BankFileData.Line(++no, l.employeeNo(), l.payeeName(), l.accountNo(), l.bankCode(),
                    l.branchCode(), l.amount(), l.currencyCode(), l.transferType(), description));
        }
        return new BankFileData(payerNo, payer.accountName(), payer.bankCode(), paymentDate, run.runNo(), "VND", out);
    }

    private TemplateView activeTemplate(UUID id, String payerBank) {
        TemplateView t = templates.get(id);
        if (!"ACTIVE".equals(t.status())) {
            throw ApiException.unprocessable("bank-file-template-inactive", "Template " + t.code() + " v"
                    + t.templateVersion() + " is INACTIVE");
        }
        if (payerBank != null && !payerBank.equalsIgnoreCase(t.bankCode())) {
            throw ApiException.unprocessable("bank-file-template-bank", "Template " + t.code() + " is for bank "
                    + t.bankCode() + ", the payer account is at " + payerBank);
        }
        return t;
    }

    private LegalEntityBankAccounts.BankAccount payer(UUID id, UUID legalEntityId) {
        LegalEntityBankAccounts.BankAccount a = payerOrNull(id);
        if (a == null || !legalEntityId.equals(a.legalEntityId()) || !a.active()) {
            throw ApiException.unprocessable("invalid-payer-account", "The payer account is not an active bank"
                    + " account of the run's legal entity");
        }
        return a;
    }

    private LegalEntityBankAccounts.BankAccount payerOrNull(UUID id) {
        LegalEntityBankAccounts api = payerAccounts.getIfAvailable();
        return api == null || id == null ? null : api.find(id).orElse(null);
    }

    private String payerNumber(UUID id) {
        LegalEntityBankAccounts api = payerAccounts.getIfAvailable();
        return (api == null ? java.util.Optional.<String>empty() : api.payerAccountNumber(id))
                .orElseThrow(() -> ApiException.conflict("payer-account-unavailable", "The number of the payer bank"
                        + " account cannot be read"));
    }

    private BigDecimal citadFrom(UUID legalEntityId, LocalDate asOf) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return null;
        }
        try {
            if (s.value(TRANSFER_RULES, new Settings.Scope(legalEntityId, null), asOf) instanceof Map<?, ?> m
                    && m.get("citadFromAmount") != null) {
                return new BigDecimal(m.get("citadFromAmount").toString());
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private void record(RunRow run, String action, Map<String, String> details) {
        AuditLog log = audit.getIfAvailable();
        if (log != null) {
            log.record(new AuditLog.BusinessAction(action, "pay", "payroll_run", run.id(), run.legalEntityId(),
                    details));
        }
    }

    private static FileView view(FileRow f, LegalEntityBankAccounts.BankAccount payer) {
        return new FileView(f.id(), f.runId(), f.legalEntityId(), f.payerBankAccountId(),
                payer == null ? null : "****" + payer.accountNoLast4(), f.templateId(), f.templateCode(),
                f.templateVersion(), f.fileSeq(), f.transferScope(), f.paymentDate(), f.lineCount(), f.totalAmount(),
                f.status(), f.generationCount(), f.createdAt(), f.sentAt(), f.cancelledAt(), f.version(),
                f.fileSha256(), f.financeApprovedAt());
    }
}
