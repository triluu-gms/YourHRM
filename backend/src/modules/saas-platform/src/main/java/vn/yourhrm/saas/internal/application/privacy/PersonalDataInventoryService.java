package vn.yourhrm.saas.internal.application.privacy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore;
import vn.yourhrm.saas.internal.infra.privacy.RetentionStore.PolicyRow;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue.Category;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue.ConsentPurpose;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The single personal-data inventory (data map) of the platform (BR-SAAS-079, US-SAAS-038/039): the categories every
 * module registers through {@link PersonalDataCatalogue}, each joined with its retention policy (tenant override over
 * the platform row; period and statutory floor) and listed with the vendor's processors and hosting location. Modules
 * that keep personal data but register nothing are reported in {@link Inventory#missingModules()}.
 */
@Service
public class PersonalDataInventoryService {

    /** Modules that keep personal data and must register (Recruitment is Phase 2). */
    static final Set<String> EXPECTED_MODULES = Set.of("core", "hr", "att", "pay");

    public record Retention(String retentionPeriod, String legalFloor, String anchorEvent, String action,
            boolean platformDefault) {
    }

    public record Entry(String module, String code, String nameVi, String nameEn, String classification,
            String piiClass, String lawfulBasis, String purposeVi, String purposeEn, List<String> fields,
            String retentionCategory, Retention retention, String consentPurpose) {
    }

    public record Inventory(String hostingLocation, List<PrivacyProperties.Processor> processors, List<Entry> entries,
            List<ConsentPurpose> consentPurposes, List<String> registeredModules, List<String> missingModules,
            List<String> categoriesWithoutRetention) {
    }

    private final ObjectProvider<PersonalDataCatalogue> catalogues;
    private final RetentionStore retention;
    private final PrivacyProperties properties;

    public PersonalDataInventoryService(ObjectProvider<PersonalDataCatalogue> catalogues, RetentionStore retention,
            PrivacyProperties properties) {
        this.catalogues = catalogues;
        this.retention = retention;
        this.properties = properties;
    }

    /** Every consent purpose declared by a module. */
    public List<ConsentPurpose> modulePurposes() {
        return catalogues.orderedStream().flatMap(c -> c.consentPurposes().stream())
                .sorted(Comparator.comparing(ConsentPurpose::code)).toList();
    }

    public List<Category> categories() {
        return catalogues.orderedStream().flatMap(c -> c.categories().stream())
                .sorted(Comparator.comparing(Category::module).thenComparing(Category::code)).toList();
    }

    @SaasTransactional(readOnly = true)
    public List<PolicyRow> retentionPolicies() {
        return retention.effective(TenantContext.current().tenantId());
    }

    @SaasTransactional(readOnly = true)
    public Inventory inventory() {
        Map<String, PolicyRow> policies = retention.effective(TenantContext.current().tenantId()).stream()
                .collect(Collectors.toMap(PolicyRow::dataCategory, Function.identity(), (a, b) -> a,
                        LinkedHashMap::new));
        List<Entry> entries = new ArrayList<>();
        Set<String> withoutRetention = new TreeSet<>();
        for (Category c : categories()) {
            PolicyRow p = c.retentionCategory() == null ? null : policies.get(c.retentionCategory());
            if (p == null) {
                withoutRetention.add(c.module() + "." + c.code());
            }
            entries.add(new Entry(c.module(), c.code(), c.nameVi(), c.nameEn(), c.classification(), c.piiClass(),
                    c.lawfulBasis(), c.purposeVi(), c.purposeEn(), c.fields(), c.retentionCategory(),
                    p == null ? null : new Retention(p.retentionPeriod(), p.legalFloor(), p.anchorEvent(), p.action(),
                            p.global()),
                    c.consentPurpose()));
        }
        Set<String> registered = new TreeSet<>(catalogues.orderedStream().map(PersonalDataCatalogue::module).toList());
        Set<String> missing = new TreeSet<>(EXPECTED_MODULES);
        missing.removeAll(registered);
        return new Inventory(properties.getHostingLocation(), List.copyOf(properties.getProcessors()), entries,
                modulePurposes(), List.copyOf(registered), List.copyOf(missing), List.copyOf(withoutRetention));
    }

    /** The inventory as an Excel workbook for the DPO (sheets: inventory, processors, retention). */
    @SaasTransactional(readOnly = true)
    public byte[] excel() {
        Inventory inv = inventory();
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("Danh muc DLCN");
            row(s, 0, "Module", "Mã", "Loại dữ liệu", "Category", "Phân loại", "PII", "Cơ sở pháp lý", "Mục đích",
                    "Purpose", "Trường dữ liệu", "Lớp lưu trữ", "Thời hạn lưu trữ", "Mức tối thiểu theo luật",
                    "Mốc tính", "Xử lý khi hết hạn", "Mục đích đồng ý", "Bên xử lý / địa điểm");
            String processors = inv.processors().stream().map(p -> p.getName() + " (" + p.getLocation() + ")")
                    .collect(Collectors.joining("; "));
            int r = 1;
            for (Entry e : inv.entries()) {
                Retention ret = e.retention();
                row(s, r++, e.module(), e.code(), e.nameVi(), e.nameEn(), e.classification(), e.piiClass(),
                        e.lawfulBasis(), e.purposeVi(), e.purposeEn(), String.join(", ", e.fields()),
                        e.retentionCategory(), ret == null ? "" : ret.retentionPeriod(),
                        ret == null ? "" : ret.legalFloor(), ret == null ? "" : ret.anchorEvent(),
                        ret == null ? "" : ret.action(), e.consentPurpose(), processors);
            }
            Sheet p = wb.createSheet("Ben xu ly");
            row(p, 0, "Tên", "Vai trò", "Dịch vụ", "Địa điểm");
            r = 1;
            for (PrivacyProperties.Processor x : inv.processors()) {
                row(p, r++, x.getName(), x.getRole(), x.getService(), x.getLocation());
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void row(Sheet s, int index, String... values) {
        Row row = s.createRow(index);
        for (int i = 0; i < values.length; i++) {
            row.createCell(i).setCellValue(values[i] == null ? "" : values[i]);
        }
    }
}
