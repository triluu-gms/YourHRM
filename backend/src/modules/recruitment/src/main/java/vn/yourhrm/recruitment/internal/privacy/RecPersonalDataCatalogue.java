package vn.yourhrm.recruitment.internal.privacy;

import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.PersonalDataCatalogue;

/**
 * Recruitment's entries in the personal-data inventory (BR-SAAS-079, BR-REC-059/061) and its candidate consent
 * purposes ({@code rec.<purpose>}, see {@link CandidateConsents}). Retention category {@code CANDIDATE} is the
 * {@code saas.retention_policy.data_category} of candidate data.
 */
@Component
class RecPersonalDataCatalogue implements PersonalDataCatalogue {

    static final String RETENTION = "CANDIDATE";

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public List<Category> categories() {
        return List.of(
                new Category("CANDIDATE_IDENTITY", "rec", "Thông tin nhận dạng ứng viên", "Candidate identity",
                        BASIC, "P2", CONSENT, "Xét tuyển", "Recruitment",
                        List.of("rec.candidate.family_name", "rec.candidate.given_name", "rec.candidate.full_name",
                                "rec.candidate.birth_date", "rec.candidate.gender_code",
                                "rec.candidate.nationality_code", "rec.candidate.profile"),
                        RETENTION, CandidateConsents.registryCode("APPLICATION_PROCESSING")),
                new Category("CANDIDATE_CONTACT", "rec", "Liên hệ ứng viên", "Candidate contact", BASIC, "P3",
                        CONSENT, "Liên hệ trong quá trình tuyển", "Contact during recruitment",
                        List.of("rec.candidate.email_enc", "rec.candidate.phone_enc", "rec.candidate.address_enc"),
                        RETENTION, CandidateConsents.registryCode("APPLICATION_PROCESSING")),
                new Category("CANDIDATE_ID_DOCUMENT", "rec", "Giấy tờ tùy thân (từ giai đoạn offer)",
                        "Identity document (from the offer stage)", BASIC, "P3", CONTRACT,
                        "Chuẩn bị giao kết hợp đồng lao động", "Preparing the labour contract",
                        List.of("rec.candidate.id_doc_enc", "rec.preboarding_item.value_enc"), RETENTION, null),
                new Category("CANDIDATE_PREBOARDING_FINANCIAL", "rec", "MST, số BHXH, tài khoản ngân hàng",
                        "Tax code, SI number, bank account", SENSITIVE, "P3", CONTRACT,
                        "Bàn giao cho hồ sơ nhân sự", "Hand-off to the employee record",
                        List.of("rec.preboarding_item.value_enc"), RETENTION, null),
                new Category("CANDIDATE_HEALTH_JUDICIAL", "rec", "Giấy khám sức khỏe, lý lịch tư pháp",
                        "Health certificate, judicial record", SENSITIVE, "P3", LEGAL_OBLIGATION,
                        "Theo yêu cầu của luật hoặc vị trí", "Where the law or the job requires",
                        List.of("rec.candidate_file.document_id", "rec.preboarding_item.document_id"), RETENTION,
                        null),
                new Category("CANDIDATE_EVALUATION", "rec", "Đánh giá ứng viên", "Candidate evaluation", BASIC, "P2",
                        LEGITIMATE_INTEREST, "Ra quyết định tuyển dụng", "Hiring decision",
                        List.of("rec.scorecard.comment", "rec.application.screening_answers",
                                "rec.candidate_file.parsed_enc"), RETENTION, null),
                new Category("CANDIDATE_TALENT_POOL", "rec", "Nguồn ứng viên tiềm năng", "Talent pool", BASIC, "P3",
                        CONSENT, "Liên hệ cho vị trí phù hợp sau này", "Contact for future openings",
                        List.of("rec.candidate.skills", "rec.candidate.profile"), RETENTION,
                        CandidateConsents.registryCode("TALENT_POOL")),
                new Category("REFERRAL_CONTACT", "rec", "Giới thiệu ứng viên", "Employee referral", BASIC, "P3",
                        CONSENT, "Liên hệ người được giới thiệu", "Contacting the referred person",
                        List.of("rec.referral.relationship_code", "rec.candidate.email_enc",
                                "rec.candidate.phone_enc"), RETENTION,
                        CandidateConsents.registryCode("REFERRAL_CONTACT")));
    }

    @Override
    public List<ConsentPurpose> consentPurposes() {
        return List.of(
                purpose("APPLICATION_PROCESSING", "Xử lý hồ sơ ứng tuyển", "Processing the application"),
                purpose("TALENT_POOL", "Lưu vào nguồn ứng viên", "Keeping in the talent pool"),
                purpose("GROUP_SHARING", "Chia sẻ trong tập đoàn", "Sharing within the group"),
                purpose("REFERRAL_CONTACT", "Liên hệ khi được giới thiệu", "Contact after a referral"));
    }

    private static ConsentPurpose purpose(String p, String vi, String en) {
        return new ConsentPurpose(CandidateConsents.registryCode(p), "rec", ConsentChecks.CANDIDATE, vi, en);
    }
}
