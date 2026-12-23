package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Tenant overrides of the vendor notification templates (BR-CORE-071): per event code × channel × locale (VI/EN) a
 * tenant row of {@code core.notification_template} shadows the vendor text in
 * {@code core.v_notification_template_effective}. The override keeps the vendor's category, mandatory flag and
 * declared placeholders: it may use only those (plus {@code deepLink}), so BR-CORE-074 still holds (no sensitive or
 * money values). Each save is a new version; the previous tenant version is deactivated and kept for history.
 * Reverting deactivates the override, and the vendor text applies again.
 */
@Service
public class NotificationTemplateOverrideService {

    static final List<String> LOCALES = List.of("vi-VN", "en-US");
    private static final Set<String> FORMATS = Set.of("TEXT", "HTML", "MARKDOWN");

    private final JdbcClient jdbc;
    private final NotificationTemplateRegistry templates;

    public NotificationTemplateOverrideService(JdbcClient jdbc, NotificationTemplateRegistry templates) {
        this.jdbc = jdbc;
        this.templates = templates;
    }

    public record Override(UUID id, int templateVersion, String subject, String body, String bodyFormat,
            Instant updatedAt, UUID updatedBy) {
    }

    /** One event × channel × locale: the vendor text (if the vendor ships this locale) and the tenant override. */
    public record Entry(String eventCode, String category, boolean mandatory, String channel, String locale,
            List<NotificationTemplateDefinition.Placeholder> placeholders, String vendorSubject, String vendorBody,
            String vendorBodyFormat, Override override) {
    }

    public record OverrideCommand(String subject, String body, String bodyFormat) {
    }

    @Transactional(readOnly = true)
    public List<Entry> list(String eventCode) {
        Map<String, Override> overrides = new LinkedHashMap<>();
        jdbc.sql("""
                        select event_code, channel, locale, id, template_version, subject, body, body_format, updated_at,
                               updated_by
                          from core.notification_template
                         where tenant_id = :t and is_active and (cast(:e as text) is null or event_code = :e)""")
                .param("t", tenant()).param("e", eventCode)
                .query((rs, n) -> overrides.put(key(rs.getString(1), rs.getString(2), rs.getString(3)),
                        new Override(rs.getObject(4, UUID.class), rs.getInt(5), rs.getString(6), rs.getString(7),
                                rs.getString(8), rs.getTimestamp(9).toInstant(), rs.getObject(10, UUID.class))))
                .list();
        List<Entry> out = new ArrayList<>();
        Map<String, NotificationTemplateDefinition> seen = new LinkedHashMap<>();
        for (NotificationTemplateDefinition t : templates.all()) {
            if (eventCode == null || eventCode.equals(t.eventCode())) {
                seen.putIfAbsent(t.eventCode() + "|" + t.channel(), t);
            }
        }
        for (NotificationTemplateDefinition base : seen.values()) {
            for (String locale : LOCALES) {
                Optional<NotificationTemplateDefinition> exact = templates.all().stream()
                        .filter(t -> t.eventCode().equals(base.eventCode()) && t.channel().equals(base.channel())
                                && t.locale().equals(locale))
                        .findFirst();
                out.add(new Entry(base.eventCode(), base.category(), base.mandatory(), base.channel(), locale,
                        base.placeholders(), exact.map(NotificationTemplateDefinition::subject).orElse(null),
                        exact.map(NotificationTemplateDefinition::body).orElse(null),
                        exact.map(NotificationTemplateDefinition::bodyFormat).orElse(null),
                        overrides.get(key(base.eventCode(), base.channel(), locale))));
            }
        }
        return out;
    }

    /** Saves (a new version of) the tenant's text for one event × channel × locale. */
    @Transactional
    public Entry save(String eventCode, String channel, String locale, OverrideCommand cmd) {
        NotificationTemplateDefinition vendor = checked(eventCode, channel, locale, cmd);
        UUID tenant = tenant();
        UUID user = TenantContext.current().userAccountId();
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(cast(:t as text) || ':tpl:' || :k, 0))")
                .param("t", tenant).param("k", key(eventCode, channel, locale)).query((rs, n) -> 1).single();
        int next = jdbc.sql("""
                        select coalesce(max(template_version), 0) + 1 from core.notification_template
                         where tenant_id = :t and event_code = :e and channel = :c and locale = :l""")
                .param("t", tenant).param("e", eventCode).param("c", channel).param("l", locale)
                .query(Integer.class).single();
        jdbc.sql("""
                        update core.notification_template set is_active = false, updated_by = :u
                         where tenant_id = :t and event_code = :e and channel = :c and locale = :l and is_active""")
                .param("u", user).param("t", tenant).param("e", eventCode).param("c", channel).param("l", locale)
                .update();
        jdbc.sql("""
                        insert into core.notification_template (tenant_id, id, event_code, channel, locale,
                               template_version, category, is_mandatory, subject, body, body_format, placeholders,
                               is_active, created_by, updated_by)
                        values (:t, :id, :e, :c, :l, :v, :cat, :m, :subject, :body, :fmt, cast(:ph as jsonb), true,
                                :u, :u)""")
                .param("t", tenant).param("id", Ids.newId()).param("e", eventCode).param("c", channel)
                .param("l", locale).param("v", next).param("cat", vendor.category()).param("m", vendor.mandatory())
                .param("subject", cmd.subject()).param("body", cmd.body())
                .param("fmt", cmd.bodyFormat() == null ? vendor.bodyFormat() : cmd.bodyFormat())
                .param("ph", placeholdersJson(vendor)).param("u", user).update();
        return entry(eventCode, channel, locale);
    }

    /** Back to the vendor text: the active override is deactivated (kept in history). */
    @Transactional
    public Entry revert(String eventCode, String channel, String locale) {
        vendorFor(eventCode, channel);
        int n = jdbc.sql("""
                        update core.notification_template set is_active = false, updated_by = :u
                         where tenant_id = :t and event_code = :e and channel = :c and locale = :l and is_active""")
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("e", eventCode)
                .param("c", channel).param("l", locale).update();
        if (n == 0) {
            throw ApiException.notFound("Template override", eventCode + "/" + channel + "/" + locale);
        }
        return entry(eventCode, channel, locale);
    }

    /** Renders a draft override with sample values, without saving it. */
    public NotificationInboxService.Preview previewDraft(String eventCode, String channel, String locale,
            OverrideCommand cmd, Map<String, Object> sample, String deepLink) {
        checked(eventCode, channel, locale, cmd);
        Map<String, Object> values = new LinkedHashMap<>(sample == null ? Map.of() : sample);
        values.putIfAbsent("deepLink", deepLink == null ? "/" : deepLink);
        String format = cmd.bodyFormat() == null ? "TEXT" : cmd.bodyFormat();
        return new NotificationInboxService.Preview(NotificationService.fill(cmd.subject(), values, false),
                NotificationService.fill(cmd.body(), values, "HTML".equals(format)), format);
    }

    // ------------------------------------------------------------------------------------ helpers

    private NotificationTemplateDefinition checked(String eventCode, String channel, String locale,
            OverrideCommand cmd) {
        NotificationTemplateDefinition vendor = vendorFor(eventCode, channel);
        if (!LOCALES.contains(locale)) {
            throw ApiException.unprocessable("invalid-locale", "Locale must be vi-VN or en-US");
        }
        String format = cmd.bodyFormat() == null ? vendor.bodyFormat() : cmd.bodyFormat();
        if (!FORMATS.contains(format)) {
            throw ApiException.unprocessable("invalid-body-format", "bodyFormat must be TEXT, HTML or MARKDOWN");
        }
        if ("IN_APP".equals(channel) && !"TEXT".equals(format)) {
            throw ApiException.unprocessable("invalid-body-format", "In-app texts are plain TEXT");
        }
        if (cmd.body() == null || cmd.body().isBlank()) {
            throw ApiException.unprocessable("body-required", "A body is required");
        }
        NotificationTemplateDefinition draft = new NotificationTemplateDefinition(eventCode, vendor.category(),
                vendor.mandatory(), channel, locale, cmd.subject(), cmd.body(), format, vendor.placeholders(), false);
        try {
            NotificationTemplateRegistry.validate(eventCode.substring(0, eventCode.indexOf('.')), draft);
        } catch (IllegalStateException e) {
            throw ApiException.unprocessable("invalid-template", e.getMessage(),
                    Map.of("allowedPlaceholders", allowed(vendor)));
        }
        return vendor;
    }

    private NotificationTemplateDefinition vendorFor(String eventCode, String channel) {
        return templates.find(eventCode, channel, NotificationTemplateRegistry.DEFAULT_LOCALE)
                .orElseThrow(() -> ApiException.notFound("Notification template", eventCode + "/" + channel));
    }

    private static List<String> allowed(NotificationTemplateDefinition vendor) {
        List<String> out = new ArrayList<>(vendor.placeholders().stream().map(p -> p.name()).toList());
        out.add("deepLink");
        return out;
    }

    private Entry entry(String eventCode, String channel, String locale) {
        return list(eventCode).stream()
                .filter(e -> e.channel().equals(channel) && e.locale().equals(locale)).findFirst().orElseThrow();
    }

    private static String placeholdersJson(NotificationTemplateDefinition t) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < t.placeholders().size(); i++) {
            var p = t.placeholders().get(i);
            b.append(i == 0 ? "" : ",").append("{\"name\":\"").append(p.name()).append("\",\"kind\":\"")
                    .append(p.kind()).append("\"}");
        }
        return b.append(']').toString();
    }

    private static String key(String e, String c, String l) {
        return e + "|" + c + "|" + l;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
