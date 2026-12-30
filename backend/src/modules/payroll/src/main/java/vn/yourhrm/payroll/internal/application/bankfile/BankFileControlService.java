package vn.yourhrm.payroll.internal.application.bankfile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore.Event;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore.Import;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore.ImportRow;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileControlStore.Line;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore;
import vn.yourhrm.payroll.internal.infra.bankfile.BankPaymentStore.FileRow;
import vn.yourhrm.payroll.internal.infra.payment.PaymentStore;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Control and status of bank payment files (BR-PAY-112, Dev4 pay-p2).
 * <ul>
 * <li><b>Hash and lock:</b> the SHA-256 of each rendered file is stored at generation ({@link #generated}); a download
 * renders the file again and must give the same hash ({@link #verify}); the file and its lines are locked in the
 * database (only lifecycle and bank result change).</li>
 * <li><b>Finance approval:</b> when the setting {@value #CONTROLS} has {@code financeApproval: true}, a file must be
 * approved (GENERATED → FINANCE_APPROVED) by someone else than its generator before it is marked sent.</li>
 * <li><b>Status import:</b> the bank's result file (CSV with a header; columns line no / account / amount / status /
 * bank reference / reason, Vietnamese or English names) marks the lines of a SENT file PAID or REJECTED, matched by
 * line number or else by the last 4 digits of the account and the amount; the file becomes CONFIRMED (all paid) or
 * PARTIALLY_REJECTED. The same result file is refused twice (hash); rows that match nothing are kept as UNMATCHED.</li>
 * <li><b>Reconciliation:</b> per file, the paid / rejected / outstanding counts and totals against the file total,
 * the rejected lines (masked), the cash pay list of the run, the imports and the control trail.</li>
 * </ul>
 * Scope: the run's legal entity; {@code pay.bankfile.approve} / {@code pay.bankfile.status}; hidden = 404.
 */
@Service
public class BankFileControlService implements SettingCatalogue {

    static final String CONTROLS = "pay.bank_file_controls";

    public record LineResult(int lineNo, String employeeNo, String payeeName, String bankCode, String accountNoMasked,
            BigDecimal amount, String status, String bankRef, String rejectReason) {
    }

    public record Totals(int count, BigDecimal amount) {
    }

    public record Reconciliation(UUID fileId, String status, String fileSha256, int lineCount, BigDecimal totalAmount,
            Map<String, Totals> byStatus, BigDecimal outstandingAmount, List<LineResult> rejected,
            Totals cashPending, Totals cashPaid, List<Import> imports, List<Event> events) {
    }

    public record ImportResult(Import summary, List<ImportRow> rows) {
    }

    private final BankFileControlStore store;
    private final BankPaymentStore files;
    private final PaymentStore payments;
    private final RunAccess runs;
    private final ObjectProvider<Settings> settings;

    BankFileControlService(BankFileControlStore store, BankPaymentStore files, PaymentStore payments, RunAccess runs,
            ObjectProvider<Settings> settings) {
        this.store = store;
        this.files = files;
        this.payments = payments;
        this.runs = runs;
        this.settings = settings;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(CONTROLS, "JSON", List.of(), Map.of(), Set.of("TENANT", "LEGAL_ENTITY"),
                false, false,
                "Kiểm soát file chi lương, ví dụ {\"financeApproval\": true}: file phải được tài chính (người khác"
                        + " người lập) phê duyệt trước khi đánh dấu đã gửi ngân hàng",
                "Bank payment file controls, e.g. {\"financeApproval\": true}: a file must be approved by finance"
                        + " (not its generator) before it is marked sent"));
    }

    // ============================================================================================ hooks

    /** A file was rendered and stored: its hash and the trail (GENERATED, or REGENERATED with the reason). */
    void generated(UUID fileId, UUID runId, byte[] content, int generation, String reason) {
        String sha = sha256(content);
        store.setHash(fileId, sha);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("generation", generation);
        d.put("bytes", content.length);
        store.event(fileId, runId, generation > 1 ? "REGENERATED" : "GENERATED", reason, sha, d);
    }

    void cancelled(List<FileRow> live, String reason) {
        for (FileRow f : live) {
            store.event(f.id(), f.runId(), "CANCELLED", reason, null, Map.of());
        }
    }

    /** The download renders the same bytes as at generation; otherwise 409 (and nothing is served). */
    void verify(FileRow f, byte[] content) {
        String expected = store.hash(f.id()).orElse(null);
        String actual = sha256(content);
        if (expected != null && !expected.equals(actual)) {
            throw ApiException.conflict("bank-file-hash-mismatch", "The file rendered now differs from the file"
                    + " generated (payer account or template changed): regenerate it with a reason");
        }
        store.event(f.id(), f.runId(), "DOWNLOADED", null, actual, Map.of());
    }

    /** Whether the file may be marked sent: GENERATED without finance approval required, or FINANCE_APPROVED. */
    void beforeSent(FileRow f) {
        if ("FINANCE_APPROVED".equals(f.status())) {
            return;
        }
        if ("GENERATED".equals(f.status()) && financeApprovalRequired(f.legalEntityId())) {
            throw ApiException.conflict("bank-file-not-approved", "The file must be approved by finance before it"
                    + " is sent");
        }
    }

    void sent(FileRow f) {
        int lines = store.markLinesSent(f.id());
        store.event(f.id(), f.runId(), "SENT", null, null, Map.of("lines", lines));
    }

    // ============================================================================================ finance

    @PayTransactional
    public FileRow approve(UUID fileId, Integer version) {
        FileRow f = visible(fileId, PayrollPermissions.BANKFILE_APPROVE, true);
        if (!"GENERATED".equals(f.status())) {
            throw ApiException.conflict("bank-file-not-generated", "Only a GENERATED file is approved (it is "
                    + f.status() + ")");
        }
        UUID me = TenantContext.current().userAccountId();
        if (me != null && me.equals(f.createdBy())) {
            throw ApiException.conflict("sod-generator-cannot-approve", "The generator of a file cannot approve it");
        }
        if (version == null || !store.approve(fileId, version)) {
            throw ApiException.conflict("stale-version", "The file was changed by someone else; reload it");
        }
        store.event(fileId, f.runId(), "FINANCE_APPROVED", null, store.hash(fileId).orElse(null), Map.of());
        return files.file(fileId, false).orElseThrow();
    }

    // ============================================================================================ status import

    @PayTransactional
    public ImportResult importStatus(UUID fileId, String sourceName, byte[] content) {
        FileRow f = visible(fileId, PayrollPermissions.BANKFILE_STATUS, true);
        if (!"SENT".equals(f.status()) && !"PARTIALLY_REJECTED".equals(f.status())) {
            throw ApiException.conflict("bank-file-not-sent", "Bank results are imported for a SENT file (it is "
                    + f.status() + ")");
        }
        if (content == null || content.length == 0) {
            throw ApiException.unprocessable("status-file-empty", "The bank result file is empty");
        }
        String sha = sha256(content);
        if (store.imported(fileId, sha)) {
            throw ApiException.conflict("status-file-already-imported", "This bank result file was already imported");
        }
        List<Map<String, String>> rows = parse(content);
        List<Line> lines = store.lines(fileId);
        Map<Integer, Line> byNo = new LinkedHashMap<>();
        lines.forEach(l -> byNo.put(l.lineNo(), l));
        UUID importId = Ids.newId();
        List<ImportRow> out = new ArrayList<>();
        List<Object[]> updates = new ArrayList<>();
        Set<UUID> taken = new java.util.HashSet<>();
        int paid = 0;
        int rejected = 0;
        int unmatched = 0;
        BigDecimal paidAmount = BigDecimal.ZERO;
        BigDecimal rejectedAmount = BigDecimal.ZERO;
        int rowNo = 0;
        for (Map<String, String> r : rows) {
            rowNo++;
            Integer lineNo = integer(r.get("line"));
            String last4 = last4(r.get("account"));
            BigDecimal amount = decimal(r.get("amount"));
            String bankStatus = r.get("status");
            String result = status(bankStatus);
            String ref = trim(r.get("ref"), 100);
            String reason = trim(r.get("reason"), 500);
            Line line = null;
            if (lineNo != null) {
                line = byNo.get(lineNo);
            } else if (last4 != null && amount != null) {
                List<Line> c = lines.stream().filter(l -> !taken.contains(l.id())
                        && last4.equals(l.accountNoLast4()) && l.amount().compareTo(amount) == 0).toList();
                line = c.size() == 1 ? c.getFirst() : null;
            }
            String match;
            if (result == null) {
                match = "INVALID";
            } else if (line == null || taken.contains(line.id())) {
                match = "UNMATCHED";
                line = null;
            } else if (amount != null && line.amount().compareTo(amount) != 0
                    || last4 != null && !last4.equals(line.accountNoLast4())) {
                match = "AMOUNT_MISMATCH";
            } else if ("PAID".equals(line.status()) || "REJECTED".equals(line.status())) {
                match = "ALREADY_FINAL";
            } else {
                match = result;
                taken.add(line.id());
                updates.add(new Object[] {line.id(), result, ref, reason});
                if ("PAID".equals(result)) {
                    paid++;
                    paidAmount = paidAmount.add(line.amount());
                } else {
                    rejected++;
                    rejectedAmount = rejectedAmount.add(line.amount());
                }
            }
            if ("UNMATCHED".equals(match) || "INVALID".equals(match) || "AMOUNT_MISMATCH".equals(match)) {
                unmatched++;
            }
            out.add(new ImportRow(rowNo, lineNo, last4, amount, trim(bankStatus, 50), ref, reason, match));
            if (line != null && !"PAID".equals(match) && !"REJECTED".equals(match)) {
                line = null;
            }
            r.put("_line", line == null ? null : line.id().toString());
        }
        // the file status after the import: every line paid = CONFIRMED; any line rejected = PARTIALLY_REJECTED
        Map<UUID, String> after = new LinkedHashMap<>();
        lines.forEach(l -> after.put(l.id(), l.status()));
        updates.forEach(u -> after.put((UUID) u[0], (String) u[1]));
        String fileStatus = after.values().stream().allMatch("PAID"::equals) ? "CONFIRMED"
                : after.containsValue("REJECTED") ? "PARTIALLY_REJECTED" : f.status();
        store.insertImport(importId, fileId, trim(sourceName, 200), sha, rows.size(), paid, rejected, unmatched,
                paidAmount, rejectedAmount, fileStatus);
        for (Object[] u : updates) {
            store.setLineResult((UUID) u[0], (String) u[1], (String) u[2], (String) u[3], importId);
        }
        for (int k = 0; k < out.size(); k++) {
            String l = rows.get(k).get("_line");
            store.insertImportRow(importId, out.get(k), l == null ? null : UUID.fromString(l));
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("importId", importId.toString());
        d.put("rows", rows.size());
        d.put("paid", paid);
        d.put("rejected", rejected);
        d.put("unmatched", unmatched);
        store.event(fileId, f.runId(), "STATUS_IMPORTED", null, sha, d);
        if (!fileStatus.equals(f.status())) {
            store.setStatus(fileId, fileStatus);
            store.event(fileId, f.runId(), fileStatus, null, null, Map.of());
        }
        Import summary = store.imports(fileId).stream().filter(i -> i.id().equals(importId)).findFirst()
                .orElseThrow();
        return new ImportResult(summary, out);
    }

    // ============================================================================================ reconciliation

    @PayTransactional(readOnly = true)
    public Reconciliation reconciliation(UUID fileId) {
        FileRow f = visible(fileId, PayrollPermissions.BANKFILE_STATUS, false);
        List<Line> lines = store.lines(fileId);
        Map<String, Totals> byStatus = new LinkedHashMap<>();
        for (String s : List.of("PENDING", "SENT", "PAID", "REJECTED")) {
            List<Line> of = lines.stream().filter(l -> s.equals(l.status())).toList();
            byStatus.put(s, new Totals(of.size(), of.stream().map(Line::amount).reduce(BigDecimal.ZERO,
                    BigDecimal::add)));
        }
        BigDecimal outstanding = f.totalAmount().subtract(byStatus.get("PAID").amount());
        List<LineResult> rejected = lines.stream().filter(l -> "REJECTED".equals(l.status()))
                .map(l -> new LineResult(l.lineNo(), l.employeeNo(), l.payeeName(), l.bankCode(),
                        "****" + l.accountNoLast4(), l.amount(), l.status(), l.bankRef(), l.rejectReason()))
                .toList();
        List<PaymentStore.CashRow> cash = f.runId() == null ? List.of() : payments.cash(f.runId(), true).stream()
                .filter(c -> c.generation() == f.generationCount()).toList();
        Totals pending = totals(cash.stream().filter(c -> "PENDING".equals(c.status())).toList());
        Totals paidCash = totals(cash.stream().filter(c -> "PAID".equals(c.status())).toList());
        return new Reconciliation(f.id(), f.status(), store.hash(fileId).orElse(null), f.lineCount(),
                f.totalAmount(), byStatus, outstanding, rejected, pending, paidCash, store.imports(fileId),
                store.events(fileId));
    }

    @PayTransactional(readOnly = true)
    public List<ImportRow> importRows(UUID fileId, UUID importId) {
        visible(fileId, PayrollPermissions.BANKFILE_STATUS, false);
        if (store.imports(fileId).stream().noneMatch(i -> i.id().equals(importId))) {
            throw ApiException.notFound("status import", importId);
        }
        return store.importRows(importId);
    }

    // ============================================================================================ helpers

    private static Totals totals(List<PaymentStore.CashRow> rows) {
        return new Totals(rows.size(), rows.stream().map(PaymentStore.CashRow::amount).reduce(BigDecimal.ZERO,
                BigDecimal::add));
    }

    boolean financeApprovalRequired(UUID legalEntityId) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return false;
        }
        try {
            return s.value(CONTROLS, new Settings.Scope(legalEntityId, null), LocalDate.now()) instanceof Map<?, ?> m
                    && Boolean.TRUE.equals(m.get("financeApproval"));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private FileRow visible(UUID fileId, String permission, boolean lock) {
        FileRow f = files.file(fileId, lock).orElseThrow(() -> ApiException.notFound("bank payment file", fileId));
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

    static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Column aliases of bank result files (lower case, no diacritics, no spaces / underscores). */
    private static final Map<String, String> COLUMNS = Map.ofEntries(
            Map.entry("lineno", "line"), Map.entry("line", "line"), Map.entry("stt", "line"),
            Map.entry("account", "account"), Map.entry("accountno", "account"), Map.entry("taikhoan", "account"),
            Map.entry("tk", "account"), Map.entry("sotaikhoan", "account"),
            Map.entry("amount", "amount"), Map.entry("sotien", "amount"), Map.entry("tien", "amount"),
            Map.entry("status", "status"), Map.entry("trangthai", "status"), Map.entry("ketqua", "status"),
            Map.entry("bankref", "ref"), Map.entry("ref", "ref"), Map.entry("magiaodich", "ref"),
            Map.entry("magd", "ref"), Map.entry("reason", "reason"), Map.entry("lydo", "reason"),
            Map.entry("rejectreason", "reason"));

    static List<Map<String, String>> parse(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        List<Map<String, String>> out = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new StringReader(text))) {
            String header = r.readLine();
            if (header == null) {
                throw ApiException.unprocessable("status-file-empty", "The bank result file is empty");
            }
            char sep = header.chars().filter(c -> c == ';').count() > header.chars().filter(c -> c == ',').count()
                    ? ';' : ',';
            List<String> cols = new ArrayList<>();
            for (String h : split(header, sep)) {
                cols.add(COLUMNS.get(key(h)));
            }
            if (!cols.contains("status") || !cols.contains("line") && !(cols.contains("account")
                    && cols.contains("amount"))) {
                throw ApiException.unprocessable("status-file-columns", "The bank result file needs a status column"
                        + " and the line number, or the account and the amount");
            }
            String row;
            while ((row = r.readLine()) != null) {
                if (row.isBlank()) {
                    continue;
                }
                List<String> v = split(row, sep);
                Map<String, String> m = new LinkedHashMap<>();
                for (int i = 0; i < cols.size() && i < v.size(); i++) {
                    if (cols.get(i) != null) {
                        m.put(cols.get(i), v.get(i).isBlank() ? null : v.get(i).strip());
                    }
                }
                out.add(m);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (out.size() > 20_000) {
            throw ApiException.unprocessable("status-file-too-large", "At most 20,000 rows");
        }
        return out;
    }

    private static List<String> split(String line, char sep) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == sep && !quoted) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    static String key(String header) {
        String n = Normalizer.normalize(header.strip(), Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replace('đ', 'd').replace('Đ', 'D');
        return n.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    /** PAID / REJECTED from the bank's status text; null = not understood. */
    static String status(String raw) {
        if (raw == null) {
            return null;
        }
        String k = key(raw);
        if (Set.of("paid", "success", "successful", "ok", "thanhcong", "dachi", "completed", "done").contains(k)) {
            return "PAID";
        }
        if (Set.of("rejected", "failed", "fail", "error", "thatbai", "loi", "tuchoi", "returned").contains(k)) {
            return "REJECTED";
        }
        return null;
    }

    private static Integer integer(String s) {
        try {
            return s == null ? null : Integer.valueOf(s.strip());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal decimal(String s) {
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s.strip().replace(",", "").replace(" ", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Only the last 4 digits of an account number are ever kept (P3). */
    private static String last4(String account) {
        if (account == null) {
            return null;
        }
        String digits = account.replaceAll("[^0-9A-Za-z]", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() <= 4 ? digits : digits.substring(digits.length() - 4);
    }

    private static String trim(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        return t.length() <= max ? t : t.substring(0, max);
    }

    static boolean same(Object a, Object b) {
        return Objects.equals(a, b);
    }
}
