package vn.yourhrm.people.internal.application.privacy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.PersonConsentRegistry;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.application.person.PersonalDataInventory;
import vn.yourhrm.people.internal.application.person.PersonalDataInventory.Classification;
import vn.yourhrm.people.internal.application.person.PersonalDataInventory.LawfulBasis;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectDirectory;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * People's registrations with the SaaS privacy registers (BR-PPL-150/151, BR-SAAS-079/080, CO-07):
 * <ul>
 * <li>{@link Catalogue}: the categories of {@link PersonalDataInventory} (People's column dictionary, the single source)
 * grouped per category, with purpose, lawful basis and the retention category they fall under; the consent purposes
 * of the optional sensitive fields;</li>
 * <li>{@link ConsentRegistry}: People's {@link PersonConsentRegistry} port answered by the SaaS registry
 * ({@link ConsentChecks}); fail closed without it, as the {@code NONE} stub did;</li>
 * <li>{@link Subjects}: the {@link DataSubjectDirectory} (ESS self person, subject existence).</li>
 * </ul>
 */
final class PeoplePrivacyRegistrations {

    private PeoplePrivacyRegistrations() {
    }

    /** Retention categories ({@code saas.retention_policy.data_category}, D-04 periods {@code [verify-legal]}). */
    static final String LABOUR_RECORDS = "HR_LABOUR_RECORD";
    static final String OPTIONAL_PROFILE = "HR_OPTIONAL_PROFILE";
    static final String CONSENT_DATA = "HR_CONSENT_DATA";

    private record Meta(String nameVi, String nameEn, String purposeVi, String purposeEn, String retention) {
    }

    private static final Map<String, Meta> META = Map.ofEntries(
            Map.entry("IDENTITY", new Meta("Nhân thân", "Identity", "Quản lý hồ sơ lao động, sổ quản lý lao động",
                    "Employee records and the statutory labour book", LABOUR_RECORDS)),
            Map.entry("IDENTIFIER", new Meta("Số định danh (CCCD, MST, BHXH)", "Identifiers (ID, tax, SI numbers)",
                    "Kê khai thuế TNCN, BHXH và báo cáo theo luật định", "PIT, social insurance and statutory filings",
                    LABOUR_RECORDS)),
            Map.entry("CONTACT", new Meta("Liên hệ, địa chỉ", "Contact and addresses", "Liên lạc với người lao động",
                    "Contacting the employee", OPTIONAL_PROFILE)),
            Map.entry("TAX", new Meta("Cư trú thuế", "Tax residency", "Xác định cư trú thuế TNCN",
                    "PIT residency determination", LABOUR_RECORDS)),
            Map.entry("EDUCATION", new Meta("Trình độ học vấn", "Education", "Quản lý nhân sự, báo cáo lao động",
                    "HR management and labour reports", OPTIONAL_PROFILE)),
            Map.entry("EMPLOYMENT", new Meta("Quan hệ lao động", "Employment", "Thực hiện hợp đồng lao động",
                    "Performing the labour contract", LABOUR_RECORDS)),
            Map.entry("PAY", new Meta("Lương thỏa thuận", "Agreed pay", "Trả lương, đóng BHXH",
                    "Payroll and social insurance", LABOUR_RECORDS)),
            Map.entry("FAMILY", new Meta("Gia đình, người phụ thuộc", "Family and dependants",
                    "Giảm trừ gia cảnh, chế độ BHXH", "PIT family deduction, SI benefits", LABOUR_RECORDS)),
            Map.entry("FINANCIAL", new Meta("Tài khoản ngân hàng", "Bank accounts", "Chi trả lương",
                    "Salary payment", LABOUR_RECORDS)),
            Map.entry("HEALTH", new Meta("Sức khỏe, BHYT, tình trạng đặc biệt", "Health, HI and special statuses",
                    "Chế độ thai sản, ốm đau, lao động đặc thù theo luật", "Statutory leave and protections",
                    LABOUR_RECORDS)),
            Map.entry("ETHNICITY", new Meta("Dân tộc", "Ethnicity", "Sổ quản lý lao động, kê khai BHXH",
                    "Labour book and SI declarations", LABOUR_RECORDS)),
            Map.entry("RELIGION", new Meta("Tôn giáo", "Religion", "Tùy chọn, theo sự đồng ý",
                    "Optional, by consent", CONSENT_DATA)));

    @Component
    static class Catalogue implements PersonalDataCatalogue {

        @Override
        public String module() {
            return "hr";
        }

        @Override
        public List<Category> categories() {
            Map<String, List<String>> fields = new TreeMap<>();
            Map<String, Classification> first = new TreeMap<>();
            PersonalDataInventory.explicitEntries().forEach((field, c) -> {
                if (!META.containsKey(c.category())) {
                    return;     // technical / reference / reporting
                }
                String key = c.category() + "|" + c.sensitive() + "|" + c.lawfulBasis();
                fields.computeIfAbsent(key, k -> new ArrayList<>()).add(field);
                first.merge(key, c, (a, b) -> a.piiClass().compareTo(b.piiClass()) >= 0 ? a : b);
            });
            List<Category> out = new ArrayList<>();
            fields.forEach((key, list) -> {
                Classification c = first.get(key);
                Meta m = META.get(c.category());
                boolean consent = c.lawfulBasis() == LawfulBasis.CONSENT;
                String basis = c.lawfulBasis() != null ? c.lawfulBasis().name()
                        : "EMPLOYMENT".equals(c.category()) || "PAY".equals(c.category()) ? CONTRACT
                        : LEGAL_OBLIGATION;
                String code = c.category() + (c.sensitive() ? "_SENSITIVE" : "") + (consent ? "_CONSENT" : "");
                list.sort(String::compareTo);
                out.add(new Category(code, "hr", m.nameVi(), m.nameEn(), c.sensitive() ? SENSITIVE : BASIC,
                        c.piiClass().name(), basis, m.purposeVi(), m.purposeEn(),
                        list.stream().map(f -> "hr." + f).toList(), consent ? CONSENT_DATA : m.retention(),
                        consent ? PersonConsentRegistry.PURPOSE_RELIGION : null));
            });
            // party / youth-union membership: a special-status type resting on consent (BR-PPL-151)
            out.add(new Category("POLITICAL_SENSITIVE_CONSENT", "hr", "Đảng viên, đoàn viên",
                    "Party / youth-union membership", SENSITIVE, "P3", CONSENT, "Tùy chọn, theo sự đồng ý",
                    "Optional, by consent", List.of("hr.special_status.status_type"), CONSENT_DATA,
                    PersonConsentRegistry.PURPOSE_POLITICAL_MEMBERSHIP));
            return out;
        }

        @Override
        public List<ConsentPurpose> consentPurposes() {
            return List.of(
                    new ConsentPurpose(PersonConsentRegistry.PURPOSE_RELIGION, "hr", ConsentChecks.PERSON,
                            "Ghi nhận tôn giáo", "Recording religion"),
                    new ConsentPurpose(PersonConsentRegistry.PURPOSE_POLITICAL_MEMBERSHIP, "hr", ConsentChecks.PERSON,
                            "Ghi nhận Đảng viên, đoàn viên", "Recording party / youth-union membership"));
        }
    }

    @Component
    static class ConsentRegistry implements PersonConsentRegistry {

        private final ObjectProvider<ConsentChecks> checks;

        ConsentRegistry(ObjectProvider<ConsentChecks> checks) {
            this.checks = checks;
        }

        @Override
        public boolean hasConsent(UUID tenantId, UUID personId, String purpose) {
            ConsentChecks c = checks.getIfAvailable();
            return c != null && c.hasConsent(tenantId, ConsentChecks.PERSON, personId, purpose, Instant.now());
        }
    }

    @Component
    static class Subjects implements DataSubjectDirectory {

        private final SelfServiceScope self;
        private final HrDb db;

        Subjects(SelfServiceScope self, HrDb db) {
            this.self = self;
            this.db = db;
        }

        @Override
        public Optional<UUID> selfPersonId(String permission) {
            try {
                return Optional.of(self.require(permission).personId());
            } catch (ApiException e) {
                return Optional.empty();
            }
        }

        @Override
        @HrTransactional(readOnly = true)
        public boolean exists(String subjectType, UUID subjectId) {
            return ConsentChecks.PERSON.equals(subjectType) && db.jdbc().sql(
                            "select exists (select 1 from hr.person where tenant_id = :t and id = :p)")
                    .param("t", TenantContext.current().tenantId()).param("p", subjectId).query(Boolean.class).single();
        }
    }
}
