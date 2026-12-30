package vn.yourhrm.recruitment.internal.pipeline;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.candidate.CandidateService;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageGateway.Delivery;
import vn.yourhrm.recruitment.internal.pipeline.CandidateMessageGateway.Outgoing;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Candidate communications (BR-REC-030, NFR-REC-010): tenant-editable bilingual templates (VI required, EN optional;
 * built-in defaults per purpose until the tenant saves its own code), rendered at send time in the candidate's locale
 * and handed to the {@link CandidateMessageGateway}. Every message, including the ones skipped for a missing address,
 * is logged in {@code rec.candidate_message} and shown on the candidate timeline; the rendered text and the address are
 * never stored. Placeholders: {@code {{candidateName}}}, {@code {{openingTitle}}}, {@code {{stageName}}}.
 */
@Service
public class CandidateMessageService {

    public static final Set<String> PURPOSES = Set.of("ACKNOWLEDGEMENT", "INVITATION", "REJECTION", "OFFER", "GENERAL");
    public static final Set<String> CHANNELS = Set.of("EMAIL", "SMS", "ZALO_OA");
    /**
     * {@code dueAt} (assessment deadline reminder, local time) and {@code portalLink} (candidate portal magic link of
     * the interview slot choice / offer answer, D-rec-dev3-02/08) are filled by automatic messages only.
     */
    static final Set<String> PLACEHOLDERS = Set.of("candidateName", "openingTitle", "stageName", "dueAt",
            "portalLink");
    /**
     * Template codes of the automatic messages other flows send through {@link #sendAutomatic} (the event name in upper
     * snake case, D-rec-int-04). {@code INTERVIEW_SLOTS_PROPOSED} is the slot-choice invitation with
     * {@code {{portalLink}}}, {@code INTERVIEW_SCHEDULED} the confirmation of a fixed slot (D-rec-r2-dev3-06). The
     * frontend mirrors this list ({@code AUTOMATIC_MESSAGE_CODES} in {@code candidates/api.ts}).
     */
    public static final List<String> AUTOMATIC_CODES = List.of("INTERVIEW_SLOTS_PROPOSED", "INTERVIEW_SCHEDULED",
            "INTERVIEW_RESCHEDULED", "INTERVIEW_CANCELLED", "INTERVIEW_REMINDER", "ASSESSMENT_ASSIGNED",
            "ASSESSMENT_REMINDER", "OFFER_SENT");
    static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*(\\w+)\\s*}}");

    public record Template(UUID id, String code, String purpose, String channel, String subjectVi, String bodyVi,
            String subjectEn, String bodyEn, boolean active, boolean builtIn, int version) {
    }

    public record MessageView(UUID id, UUID candidateId, UUID applicationId, String templateCode, String purpose,
            String channel, String locale, String status, String failureCode, boolean bulk, UUID sentBy,
            Instant sentAt) {
    }

    /** One timeline entry: STAGE (stage history), MESSAGE, FILE. */
    public record TimelineEntry(String kind, Instant at, UUID refId, UUID applicationId, String openingTitle,
            String detail, String status, String reasonCode, UUID actor) {
    }

    static final List<Template> BUILT_IN = List.of(
            builtIn("ACK_DEFAULT", "ACKNOWLEDGEMENT", "Xác nhận đã nhận hồ sơ ứng tuyển {{openingTitle}}",
                    "Chào {{candidateName}},\nChúng tôi đã nhận được hồ sơ ứng tuyển vị trí {{openingTitle}}. "
                            + "Chúng tôi sẽ liên hệ lại sau khi xem xét hồ sơ.\nTrân trọng.",
                    "We received your application for {{openingTitle}}",
                    "Dear {{candidateName}},\nThank you for applying for {{openingTitle}}. We will contact you after "
                            + "reviewing your application.\nBest regards."),
            builtIn("INVITE_DEFAULT", "INVITATION", "Mời tham gia vòng {{stageName}} – {{openingTitle}}",
                    "Chào {{candidateName}},\nChúng tôi trân trọng mời bạn tham gia vòng {{stageName}} cho vị trí "
                            + "{{openingTitle}}. Bộ phận tuyển dụng sẽ liên hệ để thống nhất thời gian.\nTrân trọng.",
                    "Invitation to the {{stageName}} step – {{openingTitle}}",
                    "Dear {{candidateName}},\nWe would like to invite you to the {{stageName}} step for "
                            + "{{openingTitle}}. Our recruiter will contact you to agree on a time.\nBest regards."),
            builtIn("REJECT_DEFAULT", "REJECTION", "Kết quả ứng tuyển vị trí {{openingTitle}}",
                    "Chào {{candidateName}},\nCảm ơn bạn đã quan tâm đến vị trí {{openingTitle}}. Rất tiếc hồ sơ "
                            + "của bạn chưa phù hợp ở thời điểm này. Chúc bạn thành công.\nTrân trọng.",
                    "Your application for {{openingTitle}}",
                    "Dear {{candidateName}},\nThank you for your interest in {{openingTitle}}. Unfortunately we will "
                            + "not move forward with your application at this time. We wish you every success.\n"
                            + "Best regards."));

    private final RecDb db;
    private final CandidateService candidates;
    private final CandidateMessageGateway gateway;
    private final ApplicationService applications;

    public CandidateMessageService(RecDb db, CandidateService candidates, CandidateMessageGateway gateway,
            ApplicationService applications) {
        this.db = db;
        this.candidates = candidates;
        this.gateway = gateway;
        this.applications = applications;
    }

    // ------------------------------------------------------------------------------------------------ templates

    @RecTransactional(readOnly = true)
    public List<Template> templates() {
        List<Template> own = db.jdbc().sql("select * from rec.candidate_message_template order by purpose, code")
                .query((rs, n) -> new Template(rs.getObject("id", UUID.class), rs.getString("code"),
                        rs.getString("purpose"), rs.getString("channel"), rs.getString("subject_vi"),
                        rs.getString("body_vi"), rs.getString("subject_en"), rs.getString("body_en"),
                        rs.getBoolean("is_active"), false, rs.getInt("version")))
                .list();
        List<Template> out = new ArrayList<>(own);
        BUILT_IN.stream().filter(b -> own.stream().noneMatch(o -> o.code().equals(b.code()))).forEach(out::add);
        return out;
    }

    /** Creates or changes a tenant template (a built-in code saved by the tenant overrides the built-in one). */
    @RecTransactional
    public Template save(String code, String purpose, String channel, String subjectVi, String bodyVi,
            String subjectEn, String bodyEn, Boolean active, Integer version) {
        if (code == null || !code.matches("^[A-Z0-9_]{1,40}$")) {
            throw ApiException.unprocessable("invalid-code", "Code must be 1-40 of A-Z, 0-9, _");
        }
        if (!PURPOSES.contains(purpose)) {
            throw ApiException.unprocessable("invalid-purpose", "Unknown purpose " + purpose);
        }
        String ch = channel == null ? "EMAIL" : channel;
        if (!CHANNELS.contains(ch)) {
            throw ApiException.unprocessable("invalid-channel", "Channel must be EMAIL, SMS or ZALO_OA");
        }
        if (bodyVi == null || bodyVi.isBlank() || ("EMAIL".equals(ch) && (subjectVi == null || subjectVi.isBlank()))) {
            throw ApiException.unprocessable("vietnamese-text-required",
                    "The Vietnamese text (and subject for e-mail) is required");
        }
        for (String t : new String[] {subjectVi, bodyVi, subjectEn, bodyEn}) {
            requireKnownPlaceholders(t);
        }
        Optional<UUID> existing = db.jdbc().sql("select id from rec.candidate_message_template where code = :c")
                .param("c", code).query(UUID.class).optional();
        if (existing.isEmpty()) {
            db.jdbc().sql("""
                    insert into rec.candidate_message_template (tenant_id, id, code, purpose, channel, subject_vi,
                           body_vi, subject_en, body_en, is_active, created_by, updated_by)
                    values (:t, :id, :c, :p, :ch, :svi, :bvi, :sen, :ben, :a, :u, :u)""")
                    .param("t", PipelineTemplateService.tenant()).param("id", Ids.newId()).param("c", code)
                    .param("p", purpose).param("ch", ch).param("svi", subjectVi).param("bvi", bodyVi)
                    .param("sen", blank(subjectEn)).param("ben", blank(bodyEn)).param("a", active == null || active)
                    .param("u", PipelineTemplateService.user()).update();
        } else {
            int n = db.jdbc().sql("""
                    update rec.candidate_message_template set purpose = :p, channel = :ch, subject_vi = :svi,
                           body_vi = :bvi, subject_en = :sen, body_en = :ben, is_active = coalesce(:a, is_active),
                           version = version + 1, updated_by = :u
                     where id = :id and version = :v""")
                    .param("p", purpose).param("ch", ch).param("svi", subjectVi).param("bvi", bodyVi)
                    .param("sen", blank(subjectEn)).param("ben", blank(bodyEn)).param("a", active)
                    .param("u", PipelineTemplateService.user()).param("id", existing.get())
                    .param("v", version == null ? -1 : version).update();
            if (n == 0) {
                throw PipelineTemplateService.stale();
            }
        }
        return templates().stream().filter(t -> t.code().equals(code)).findFirst().orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ sending

    /**
     * Sends a template to a candidate, optionally about one of the candidate's applications (then the application
     * must be in the caller's manage scope). {@code locale} vi-VN (default) or en-US; English falls back to Vietnamese
     * when the template has no English text.
     */
    @RecTransactional
    public MessageView send(UUID candidateId, UUID applicationId, String templateCode, String locale, boolean bulk) {
        Template t = templates().stream().filter(x -> x.code().equals(templateCode) && x.active()).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("unknown-template", "No active template " + templateCode));
        CandidateService.CandidateView c = candidates.get(candidateId);
        if (!"ACTIVE".equals(c.status())) {
            throw ApiException.conflict("candidate-not-active", "The candidate is " + c.status());
        }
        Map<String, String> values = new HashMap<>();
        values.put("candidateName", c.fullName());
        String wanted = "en-US".equals(locale) ? "en-US" : "vi-VN";
        String loc = "en-US".equals(wanted) && t.bodyEn() != null ? "en-US" : "vi-VN";
        if (applicationId != null) {
            applications.requireManageable(applicationId, null);
            var app = db.jdbc().sql("""
                    select a.candidate_id, o.title_vi, o.title_en, s.name_vi, s.name_en from rec.application a
                      join rec.job_opening o on o.id = a.job_opening_id
                      left join rec.pipeline_stage s on s.id = a.current_stage_id where a.id = :id""")
                    .param("id", applicationId).query().listOfRows().getFirst();
            if (!candidateId.equals(app.get("candidate_id"))) {
                throw ApiException.unprocessable("application-of-other-candidate",
                        "The application belongs to another candidate");
            }
            boolean en = "en-US".equals(loc);
            values.put("openingTitle", pick(en, app.get("title_en"), app.get("title_vi")));
            values.put("stageName", pick(en, app.get("name_en"), app.get("name_vi")));
        }
        UUID id = deliver(t, candidateId, applicationId, loc, values, bulk);
        return messages(candidateId).stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    /**
     * An automatic message of another flow (interview scheduled / rescheduled / cancelled / reminder, assessment
     * assigned, offer sent) when the tenant has an active template for it: the template code is the event name in
     * upper snake case ({@code rec.InterviewScheduled} → {@code INTERVIEW_SCHEDULED}). The calling flow authorised its
     * action, so there is no manage-scope check. {@code refs} become placeholders next to {@code candidateName}
     * (dates as ISO text). Empty when no template is configured or the candidate is not ACTIVE.
     */
    @RecTransactional
    public Optional<UUID> sendAutomatic(UUID candidateId, String eventCode, Map<String, Object> refs) {
        String code = templateCode(eventCode);
        Optional<Template> t = templates().stream().filter(x -> x.code().equals(code) && x.active()).findFirst();
        if (t.isEmpty()) {
            return Optional.empty();
        }
        CandidateService.CandidateView c = candidates.get(candidateId);
        if (!"ACTIVE".equals(c.status())) {
            return Optional.empty();
        }
        Map<String, String> values = new HashMap<>();
        refs.forEach((k, v) -> values.put(k, v == null ? "" : v.toString()));
        values.put("candidateName", c.fullName());
        return Optional.of(deliver(t.get(), candidateId, null, "vi-VN", values, false));
    }

    /** True when the tenant has an active template for the automatic message {@code eventCode}. */
    @RecTransactional(readOnly = true)
    public boolean hasActiveTemplate(String eventCode) {
        String code = templateCode(eventCode);
        return templates().stream().anyMatch(x -> x.code().equals(code) && x.active());
    }

    /**
     * {@code rec.InterviewScheduled} → {@code INTERVIEW_SCHEDULED}, {@code rec.InterviewSlotsProposed} →
     * {@code INTERVIEW_SLOTS_PROPOSED}.
     */
    static String templateCode(String eventCode) {
        String name = eventCode.startsWith("rec.") ? eventCode.substring(4) : eventCode;
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replace('.', '_').toUpperCase(java.util.Locale.ROOT);
    }

    private UUID deliver(Template t, UUID candidateId, UUID applicationId, String loc, Map<String, String> values,
            boolean bulk) {
        String subject = render("en-US".equals(loc) ? t.subjectEn() : t.subjectVi(), values);
        String body = render("en-US".equals(loc) ? t.bodyEn() : t.bodyVi(), values);
        Optional<String> to = "EMAIL".equals(t.channel()) ? candidates.emailForDelivery(candidateId)
                : candidates.phoneForDelivery(candidateId);
        UUID id = Ids.newId();
        Delivery d = to.isEmpty() ? new Delivery("SKIPPED", null, "no-address")
                : gateway.send(new Outgoing(PipelineTemplateService.tenant(), id, t.channel(), to.get(), subject, body));
        db.jdbc().sql("""
                insert into rec.candidate_message (tenant_id, id, candidate_id, application_id, template_id,
                       template_code, purpose, channel, locale, status, failure_code, gateway_ref, is_bulk, sent_by,
                       created_by, updated_by)
                values (:t, :id, :c, :a, :tpl, :code, :p, :ch, :loc, :st, :fail, :ref, :bulk, :u, :u, :u)""")
                .param("t", PipelineTemplateService.tenant()).param("id", id).param("c", candidateId)
                .param("a", applicationId).param("tpl", t.id()).param("code", t.code()).param("p", t.purpose())
                .param("ch", t.channel()).param("loc", loc).param("st", d.status()).param("fail", d.failureCode())
                .param("ref", d.gatewayRef()).param("bulk", bulk).param("u", PipelineTemplateService.user()).update();
        return id;
    }

    /** The application's candidate, for bulk sends by application. */
    @RecTransactional(readOnly = true)
    public UUID candidateOf(UUID applicationId) {
        return db.jdbc().sql("select candidate_id from rec.application where id = :id").param("id", applicationId)
                .query(UUID.class).optional().orElseThrow(() -> ApiException.notFound("Application", applicationId));
    }

    @RecTransactional(readOnly = true)
    public List<MessageView> messages(UUID candidateId) {
        return db.jdbc().sql("""
                select * from rec.candidate_message where candidate_id = :c order by sent_at desc, id desc""")
                .param("c", candidateId).query((rs, n) -> new MessageView(rs.getObject("id", UUID.class),
                        rs.getObject("candidate_id", UUID.class), rs.getObject("application_id", UUID.class),
                        rs.getString("template_code"), rs.getString("purpose"), rs.getString("channel"),
                        rs.getString("locale"), rs.getString("status"), rs.getString("failure_code"),
                        rs.getBoolean("is_bulk"), rs.getObject("sent_by", UUID.class),
                        rs.getTimestamp("sent_at").toInstant()))
                .list();
    }

    /** The candidate timeline: stage changes of every application, messages and files, newest first. */
    @RecTransactional(readOnly = true)
    public List<TimelineEntry> timeline(UUID candidateId) {
        candidates.get(candidateId);
        List<TimelineEntry> out = new ArrayList<>(db.jdbc().sql("""
                select h.id, h.changed_at, h.application_id, o.title_vi, coalesce(s.name_vi, '') as stage,
                       h.to_status, h.reason_code, h.changed_by
                  from rec.stage_history h join rec.application a on a.id = h.application_id
                  join rec.job_opening o on o.id = a.job_opening_id
                  left join rec.pipeline_stage s on s.id = h.to_stage_id
                 where a.candidate_id = :c""").param("c", candidateId)
                .query((rs, n) -> new TimelineEntry("STAGE", rs.getTimestamp("changed_at").toInstant(),
                        rs.getObject("id", UUID.class), rs.getObject("application_id", UUID.class),
                        rs.getString("title_vi"), rs.getString("stage"), rs.getString("to_status"),
                        rs.getString("reason_code"), rs.getObject("changed_by", UUID.class)))
                .list());
        messages(candidateId).forEach(m -> out.add(new TimelineEntry("MESSAGE", m.sentAt(), m.id(), m.applicationId(),
                null, m.templateCode() + " (" + m.channel() + ", " + m.locale() + ")", m.status(), null, m.sentBy())));
        db.jdbc().sql("select id, file_type, parse_status, uploaded_at, created_by from rec.candidate_file where candidate_id = :c")
                .param("c", candidateId).query().listOfRows().forEach(r -> out.add(new TimelineEntry("FILE",
                        ((java.sql.Timestamp) r.get("uploaded_at")).toInstant(), (UUID) r.get("id"), null, null,
                        (String) r.get("file_type"), (String) r.get("parse_status"), null, (UUID) r.get("created_by"))));
        out.sort(Comparator.comparing(TimelineEntry::at).reversed());
        return out;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    static String render(String text, Map<String, String> values) {
        if (text == null) {
            return null;
        }
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(values.getOrDefault(m.group(1), "")));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void requireKnownPlaceholders(String text) {
        if (text == null) {
            return;
        }
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            if (!PLACEHOLDERS.contains(m.group(1))) {
                throw ApiException.unprocessable("unknown-placeholder", "Unknown placeholder {{" + m.group(1)
                        + "}}; allowed: " + PLACEHOLDERS, new LinkedHashMap<>(Map.of("placeholder", m.group(1))));
            }
        }
    }

    private static String pick(boolean en, Object enValue, Object viValue) {
        return en && enValue != null ? enValue.toString() : viValue == null ? "" : viValue.toString();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static Template builtIn(String code, String purpose, String svi, String bvi, String sen, String ben) {
        return new Template(null, code, purpose, "EMAIL", svi, bvi, sen, ben, true, true, 0);
    }
}
