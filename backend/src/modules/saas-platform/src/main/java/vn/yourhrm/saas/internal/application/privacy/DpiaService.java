package vn.yourhrm.saas.internal.application.privacy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;
import vn.yourhrm.saas.internal.application.privacy.PersonalDataInventoryService.Entry;
import vn.yourhrm.saas.internal.application.privacy.PersonalDataInventoryService.Inventory;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The tenant's DPIA template pre-filled with the platform's inputs (BR-SAAS-083, US-SAAS-044): the personal-data
 * inventory (sensitive categories first, lawful basis, retention and statutory floor), the processors and their
 * hosting location, the security measures, the in-country hosting statement and the reference of the vendor's own
 * DPIA as processor. The assessment itself (necessity, risks, mitigations, sign-off) is the tenant DPO's work: those
 * sections are left as prompts. Rendered as JSON and as printable HTML; the content of the vendor DPIA is a
 * Security / DPO document, not built here.
 */
@Service
public class DpiaService {

    public record Section(String code, String titleVi, String titleEn, List<String> lines, boolean toComplete) {
    }

    public record Dpia(String tenantName, Instant generatedAt, String hostingLocation, String vendorDpiaReference,
            List<Section> sections, Inventory inventory) {
    }

    private final PersonalDataInventoryService inventory;
    private final RetentionStore tenants;
    private final PrivacyProperties properties;
    private final BusinessClock clock;

    public DpiaService(PersonalDataInventoryService inventory, RetentionStore tenants, PrivacyProperties properties,
            BusinessClock clock) {
        this.inventory = inventory;
        this.tenants = tenants;
        this.properties = properties;
        this.clock = clock;
    }

    @SaasTransactional(readOnly = true)
    public Dpia template() {
        Inventory inv = inventory.inventory();
        List<Section> sections = new ArrayList<>();
        sections.add(new Section("1", "Mô tả hoạt động xử lý", "Description of the processing", List.of(
                "Bên kiểm soát / Controller: " + tenants.tenantName(TenantContext.current().tenantId()),
                "Bên xử lý / Processor: " + inv.processors().stream().map(p -> p.getName() + " (" + p.getRole()
                        + ", " + p.getLocation() + ")").collect(Collectors.joining("; ")),
                "Hệ thống: YourHRM (quản trị nhân sự, chấm công, tiền lương)",
                "Module đăng ký danh mục: " + String.join(", ", inv.registeredModules())), false));
        List<String> sensitive = new ArrayList<>();
        List<String> basic = new ArrayList<>();
        for (Entry e : inv.entries()) {
            String line = e.module() + "." + e.code() + " - " + nz(e.nameVi()) + " [" + e.piiClass() + ", "
                    + nz(e.lawfulBasis()) + "]: " + nz(e.purposeVi()) + "; lưu trữ "
                    + (e.retention() == null ? "CHƯA XÁC ĐỊNH" : e.retention().retentionPeriod()
                            + (e.retention().legalFloor() == null ? "" : " (tối thiểu " + e.retention().legalFloor() + ")"));
            (PersonalDataCatalogue.SENSITIVE.equals(e.classification()) ? sensitive : basic).add(line);
        }
        sections.add(new Section("2", "Dữ liệu cá nhân nhạy cảm", "Sensitive personal data", sensitive, false));
        sections.add(new Section("3", "Dữ liệu cá nhân cơ bản", "Basic personal data", basic, false));
        sections.add(new Section("4", "Mục đích cần sự đồng ý", "Purposes based on consent",
                inv.consentPurposes().stream().map(p -> p.code() + " - " + nz(p.nameVi())).toList(), false));
        sections.add(new Section("5", "Biện pháp bảo vệ", "Security measures",
                List.copyOf(properties.getSecurityMeasures()), false));
        sections.add(new Section("6", "Lưu trữ trong nước và chuyển dữ liệu ra nước ngoài",
                "In-country hosting and cross-border transfer", List.of(
                        "Dữ liệu được lưu trữ tại: " + inv.hostingLocation()
                                + " (BR-SAAS-024); không chuyển dữ liệu ra nước ngoài khi chưa có đánh giá tác động.",
                        "Hồ sơ DPIA của bên xử lý: " + properties.getVendorDpiaReference()), false));
        if (!inv.missingModules().isEmpty() || !inv.categoriesWithoutRetention().isEmpty()) {
            List<String> gaps = new ArrayList<>();
            inv.missingModules().forEach(m -> gaps.add("Module chưa đăng ký danh mục: " + m));
            inv.categoriesWithoutRetention().forEach(c -> gaps.add("Chưa có thời hạn lưu trữ: " + c));
            sections.add(new Section("7", "Khoảng trống cần xử lý", "Gaps to resolve", gaps, true));
        }
        sections.add(new Section("8", "Đánh giá sự cần thiết và tương xứng", "Necessity and proportionality",
                List.of("[DPO điền]"), true));
        sections.add(new Section("9", "Rủi ro và biện pháp giảm thiểu", "Risks and mitigations",
                List.of("[DPO điền]"), true));
        sections.add(new Section("10", "Phê duyệt", "Sign-off", List.of("[Người đại diện theo pháp luật / DPO]"),
                true));
        return new Dpia(tenants.tenantName(TenantContext.current().tenantId()), clock.now(), inv.hostingLocation(),
                properties.getVendorDpiaReference(), sections, inv);
    }

    @SaasTransactional(readOnly = true)
    public String html() {
        Dpia d = template();
        StringBuilder b = new StringBuilder("<!DOCTYPE html><html lang=\"vi\"><head><meta charset=\"utf-8\">"
                + "<title>DPIA</title></head><body>");
        b.append("<h1>Hồ sơ đánh giá tác động xử lý dữ liệu cá nhân (DPIA)</h1><p>")
                .append(esc(d.tenantName())).append(" - ").append(d.generatedAt()).append("</p>");
        for (Section s : d.sections()) {
            b.append("<h2>").append(esc(s.code())).append(". ").append(esc(s.titleVi())).append(" / ")
                    .append(esc(s.titleEn())).append("</h2><ul>");
            s.lines().forEach(l -> b.append("<li>").append(esc(l)).append("</li>"));
            b.append("</ul>");
        }
        return b.append("<p><em>[verify-legal] Mẫu chỉ là đầu vào; nội dung đánh giá thuộc trách nhiệm của DPO."
                + "</em></p></body></html>").toString();
    }

    private static String esc(String s) {
        return HtmlUtils.htmlEscape(nz(s));
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
