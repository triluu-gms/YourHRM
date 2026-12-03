package vn.yourhrm.payroll.internal.application.bankfile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileRenderer.RenderedFile;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileData;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileTemplateStore;
import vn.yourhrm.payroll.internal.infra.bankfile.BankFileTemplateStore.TemplateRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Configurable bank file templates (US-PAY-099, BR-PAY-110, NFR-PAY-010/011): per bank a format (CSV, XLSX,
 * FIXED_WIDTH, XML), a field mapping with padding, an encoding and the Vietnamese-diacritics rule, versioned. A
 * template is never edited: a change is a new {@code template_version} of the same code, so a generated file keeps
 * pointing at the exact layout it used ({@code bank_payment_file.template_code / template_version}); old versions can
 * be made INACTIVE. Platform-provided (global) templates are read-only and can be copied into a tenant version.
 *
 * <p>{@link #preview} renders a template on built-in sample data (Vietnamese names, fake account numbers) so the
 * layout can be checked against the bank before the first run. {@link #render} is the API the bank file of an
 * approved run (US-PAY-100) calls with the run's lines; it authorises nothing (the run does) and never logs values.
 * Tenant-wide configuration: {@code pay.bankfile.view} / {@code pay.bankfile.update}.
 */
@Service
public class BankFileTemplateService {

    static final Set<String> SCOPES = Set.of("SAME_BANK", "INTERBANK", "BOTH");
    private static final Pattern CODE = Pattern.compile("[A-Z0-9][A-Z0-9_.-]{0,39}");

    public record TemplateView(UUID id, String code, String bankCode, String name, int templateVersion,
            String fileFormat, String transferScope, String encoding, Map<String, Object> layout, String status,
            boolean global, int version) {
    }

    /** A template as entered; on a new version, null values are taken from the source version. */
    public record TemplateInput(String code, String bankCode, String name, String fileFormat, String transferScope,
            String encoding, Map<String, Object> layout) {
    }

    private final BankFileTemplateStore store;

    public BankFileTemplateService(BankFileTemplateStore store) {
        this.store = store;
    }

    @PayTransactional(readOnly = true)
    public List<TemplateView> list(String bankCode, String status) {
        return store.list(upper(bankCode), upper(status)).stream().map(BankFileTemplateService::view).toList();
    }

    @PayTransactional(readOnly = true)
    public TemplateView get(UUID id) {
        return view(row(id));
    }

    @PayTransactional
    public TemplateView create(TemplateInput in) {
        String code = upper(in.code());
        if (code == null || !CODE.matcher(code).matches()) {
            throw ApiException.unprocessable("invalid-code", "The code is 1-40 of A-Z, 0-9, _ . -");
        }
        if (store.maxTenantVersion(code) > 0) {
            throw ApiException.conflict("bank-file-template-code-taken", "Template " + code + " exists; add a new"
                    + " version to change it");
        }
        return view(row(insert(code, in, null, 1)));
    }

    /** A new version of the template's code (from a global template: the tenant's first own version). */
    @PayTransactional
    public TemplateView newVersion(UUID sourceId, TemplateInput in) {
        TemplateRow src = row(sourceId);
        int next = store.maxTenantVersion(src.code()) + 1;
        if (!src.tenantId().equals(TenantContext.current().tenantId())) {
            next = Math.max(next, src.templateVersion() + 1);
        }
        return view(row(insert(src.code(), in, src, next)));
    }

    @PayTransactional
    public TemplateView setStatus(UUID id, String status, Integer version) {
        TemplateRow r = row(id);
        String st = upper(status);
        if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        if (!r.tenantId().equals(TenantContext.current().tenantId())) {
            throw ApiException.conflict("bank-file-template-global", "A platform template cannot be changed; add a"
                    + " version of your own");
        }
        if (version == null || !store.setStatus(id, st, version)) {
            throw ApiException.conflict("stale-version", "The template was changed by someone else; reload it");
        }
        return view(row(id));
    }

    /** Renders the template on sample data (two Vietnamese payees, fake accounts). */
    @PayTransactional(readOnly = true)
    public RenderedFile preview(UUID id) {
        return BankFileRenderer.render(layout(row(id)), sample());
    }

    /**
     * US-PAY-100 API: renders {@code data} with the template (ACTIVE or not: a file is regenerated with the version it
     * was first made with). Account numbers in {@code data} are P3: never logged or persisted in clear.
     */
    @PayTransactional(readOnly = true)
    public RenderedFile render(UUID templateId, BankFileData data) {
        return BankFileRenderer.render(layout(row(templateId)), data);
    }

    /** The validated layout of a template. */
    @PayTransactional(readOnly = true)
    public BankFileLayout layout(UUID templateId) {
        return layout(row(templateId));
    }

    static BankFileData sample() {
        return new BankFileData("0011004455667", "Công ty TNHH Mẫu Việt", "VCB", LocalDate.of(2027, 2, 5),
                "PR-2027-01", "VND", List.of(
                        new BankFileData.Line(1, "NV0001", "Nguyễn Thị Ánh Tuyết", "1903456789012", "TCB", null,
                                new BigDecimal("18450000"), "VND", "NAPAS", "Lương tháng 01/2027"),
                        new BankFileData.Line(2, "NV0002", "Đặng Văn Đức", "0071000123456", "VCB", "0071",
                                new BigDecimal("9720500"), "VND", "SAME_BANK", "Lương tháng 01/2027")));
    }

    private UUID insert(String code, TemplateInput in, TemplateRow src, int templateVersion) {
        String bank = firstNonNull(upper(in.bankCode()), src == null ? null : src.bankCode());
        String name = firstNonNull(blankToNull(in.name()), src == null ? null : src.name());
        String fmt = firstNonNull(upper(in.fileFormat()), src == null ? null : src.fileFormat());
        String scope = firstNonNull(upper(in.transferScope()), src == null ? "BOTH" : src.transferScope());
        String enc = firstNonNull(upper(in.encoding()), src == null ? "UTF-8" : src.encoding());
        Map<String, Object> layout = in.layout() != null ? in.layout() : src == null ? null : src.layout();
        if (bank == null || name == null) {
            throw ApiException.unprocessable("bank-file-template-incomplete", "The bank code and the name are"
                    + " required");
        }
        if (!SCOPES.contains(scope)) {
            throw ApiException.unprocessable("invalid-transfer-scope", "The transfer scope is SAME_BANK, INTERBANK"
                    + " or BOTH");
        }
        if (layout == null) {
            throw ApiException.unprocessable("invalid-bank-file-layout", "The layout is required");
        }
        BankFileLayout validated = BankFileLayout.of(fmt, enc, layout);
        BankFileRenderer.render(validated, sample()); // the template must render the sample (e.g. widths, encoding)
        return store.insert(code, bank, name, templateVersion, validated.fileFormat(), scope, enc, layout);
    }

    private TemplateRow row(UUID id) {
        return store.get(id).orElseThrow(() -> ApiException.notFound("bank file template", id));
    }

    private static BankFileLayout layout(TemplateRow r) {
        return BankFileLayout.of(r.fileFormat(), r.encoding(), r.layout());
    }

    private static TemplateView view(TemplateRow r) {
        return new TemplateView(r.id(), r.code(), r.bankCode(), r.name(), r.templateVersion(), r.fileFormat(),
                r.transferScope(), r.encoding(), r.layout(), r.status(),
                !r.tenantId().equals(TenantContext.current().tenantId()), r.version());
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static <T> T firstNonNull(T a, T b) {
        return a != null ? a : b;
    }
}
