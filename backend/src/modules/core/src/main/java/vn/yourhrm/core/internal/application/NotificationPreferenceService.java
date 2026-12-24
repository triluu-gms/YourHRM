package vn.yourhrm.core.internal.application;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * A user's notification preferences (BR-CORE-072) and delivery settings (BR-CORE-073): channels per category, digest
 * per category, quiet hours, digest time and fallback channel. Mandatory categories (security, payslip, workflow tasks)
 * may change channel but never be switched off: at least one channel stays. A mandatory event in an ordinary category
 * (e.g. a statutory reminder) ignores an opt-out and is delivered in-app at least, never held for a digest. Without a
 * stored preference every channel of the category's templates is used.
 */
@Service
public class NotificationPreferenceService {

    /** Categories the user may never switch off (BR-CORE-072). */
    static final Set<String> ALWAYS_MANDATORY = Set.of("SECURITY", "WORKFLOW", "PAYSLIP");
    /** CORE-P2-14: never switched off, but held by quiet hours unless the task has an SLA or is overdue. */
    static final String WORKFLOW = "WORKFLOW";
    /** Categories that are not user-facing preferences. */
    static final Set<String> HIDDEN = Set.of("DIGEST");
    static final Set<String> CHANNELS = Set.of("IN_APP", "EMAIL", "PUSH", "ZALO_ZNS", "SMS");

    private final JdbcClient jdbc;
    private final NotificationTemplateRegistry templates;

    public NotificationPreferenceService(JdbcClient jdbc, NotificationTemplateRegistry templates) {
        this.jdbc = jdbc;
        this.templates = templates;
    }

    public record CategoryPreference(String category, boolean mandatory, List<String> availableChannels,
            List<String> channels, boolean digest, boolean customised) {
    }

    public record DeliverySettings(LocalTime quietFrom, LocalTime quietTo, LocalTime digestTime,
            String fallbackChannel) {

        static final DeliverySettings DEFAULT = new DeliverySettings(null, null, LocalTime.of(8, 0), null);
    }

    public record Preferences(List<CategoryPreference> categories, DeliverySettings settings) {
    }

    public record CategoryUpdate(String category, List<String> channels, Boolean digest) {
    }

    /** What delivery needs for one recipient and category. */
    public record Effective(Set<String> channels, boolean digest, boolean mandatory, DeliverySettings settings) {
    }

    // ------------------------------------------------------------------------------------ the caller's own

    @Transactional(readOnly = true)
    public Preferences mine() {
        UUID user = user();
        Map<String, Stored> stored = stored(tenant(), user);
        List<CategoryPreference> out = new ArrayList<>();
        catalogue().forEach((category, info) -> {
            Stored s = stored.get(category);
            List<String> channels = s == null ? List.copyOf(info.channels()) : List.copyOf(s.channels());
            out.add(new CategoryPreference(category, info.mandatory(), List.copyOf(info.channels()), channels,
                    s != null && s.digest(), s != null));
        });
        return new Preferences(out, settings(tenant(), user));
    }

    @Transactional
    public Preferences update(List<CategoryUpdate> categories, DeliverySettings settings) {
        UUID tenant = tenant();
        UUID user = user();
        Map<String, CategoryInfo> catalogue = catalogue();
        for (CategoryUpdate u : categories == null ? List.<CategoryUpdate>of() : categories) {
            CategoryInfo info = catalogue.get(u.category());
            if (info == null) {
                throw ApiException.unprocessable("unknown-category", "Unknown notification category " + u.category());
            }
            Set<String> channels = new TreeSet<>(u.channels() == null ? List.of() : u.channels());
            if (!info.channels().containsAll(channels)) {
                throw ApiException.unprocessable("channel-not-available",
                        "Category " + u.category() + " is sent only on " + info.channels());
            }
            if (info.mandatory() && channels.isEmpty()) {
                throw ApiException.unprocessable("mandatory-category",
                        "Category " + u.category() + " is mandatory: keep at least one channel");
            }
            boolean digest = Boolean.TRUE.equals(u.digest());
            if (digest && info.mandatory()) {
                throw ApiException.unprocessable("digest-not-allowed",
                        "Mandatory category " + u.category() + " is always sent at once");
            }
            jdbc.sql("""
                            insert into core.notification_preference (tenant_id, id, user_id, category, channels, digest)
                            values (:t, :id, :u, :c, cast(:ch as text[]), :d)
                            on conflict (tenant_id, user_id, category) do update
                               set channels = excluded.channels, digest = excluded.digest,
                                   version = core.notification_preference.version + 1""")
                    .param("t", tenant).param("id", Ids.newId()).param("u", user).param("c", u.category())
                    .param("ch", channels.toArray(String[]::new)).param("d", digest).update();
        }
        if (settings != null) {
            if ((settings.quietFrom() == null) != (settings.quietTo() == null)
                    || (settings.quietFrom() != null && settings.quietFrom().equals(settings.quietTo()))) {
                throw ApiException.unprocessable("invalid-quiet-hours",
                        "Quiet hours need a start and a different end (or neither)");
            }
            if (settings.fallbackChannel() != null && !CHANNELS.contains(settings.fallbackChannel())) {
                throw ApiException.unprocessable("invalid-channel", "Unknown channel " + settings.fallbackChannel());
            }
            jdbc.sql("""
                            insert into core.notification_user_setting (tenant_id, user_id, quiet_from, quiet_to,
                                   digest_time, fallback_channel)
                            values (:t, :u, :qf, :qt, :dt, :fb)
                            on conflict (tenant_id, user_id) do update
                               set quiet_from = excluded.quiet_from, quiet_to = excluded.quiet_to,
                                   digest_time = excluded.digest_time, fallback_channel = excluded.fallback_channel,
                                   version = core.notification_user_setting.version + 1""")
                    .param("t", tenant).param("u", user).param("qf", settings.quietFrom())
                    .param("qt", settings.quietTo())
                    .param("dt", settings.digestTime() == null ? LocalTime.of(8, 0) : settings.digestTime())
                    .param("fb", settings.fallbackChannel()).update();
        }
        return mine();
    }

    // ------------------------------------------------------------------------------------ delivery

    /** The recipient's effective preference for a category (in the sender's transaction). */
    public Effective effective(UUID tenant, UUID user, String category, boolean eventMandatory) {
        CategoryInfo info = catalogue().getOrDefault(category,
                new CategoryInfo(ALWAYS_MANDATORY.contains(category), new TreeSet<>(Set.of("IN_APP", "EMAIL"))));
        boolean mandatory = info.mandatory() || eventMandatory;
        Stored s = stored(tenant, user).get(category);
        Set<String> channels = s == null ? info.channels() : s.channels();
        if (mandatory && channels.isEmpty()) {
            channels = Set.of("IN_APP");
        }
        return new Effective(channels, s != null && s.digest() && !mandatory, mandatory, settings(tenant, user));
    }

    public DeliverySettings settings(UUID tenant, UUID user) {
        return jdbc.sql("""
                        select quiet_from, quiet_to, digest_time, fallback_channel from core.notification_user_setting
                         where tenant_id = :t and user_id = :u""")
                .param("t", tenant).param("u", user)
                .query((rs, n) -> new DeliverySettings(time(rs.getTime(1)), time(rs.getTime(2)), time(rs.getTime(3)),
                        rs.getString(4)))
                .optional().orElse(DeliverySettings.DEFAULT);
    }

    // ------------------------------------------------------------------------------------ helpers

    private record CategoryInfo(boolean mandatory, Set<String> channels) {
    }

    private record Stored(Set<String> channels, boolean digest) {
    }

    /** Category → (mandatory, channels) from the registered templates. */
    Map<String, CategoryInfo> catalogue() {
        Map<String, Boolean> mandatory = new LinkedHashMap<>();
        Map<String, Set<String>> channels = new LinkedHashMap<>();
        List<NotificationTemplateDefinition> all = new ArrayList<>(templates.all());
        all.sort((a, b) -> a.category().compareTo(b.category()));
        for (NotificationTemplateDefinition t : all) {
            if (t.category() == null || HIDDEN.contains(t.category())) {
                continue;
            }
            mandatory.put(t.category(), ALWAYS_MANDATORY.contains(t.category()));
            channels.computeIfAbsent(t.category(), k -> new TreeSet<>()).add(t.channel());
        }
        Map<String, CategoryInfo> out = new LinkedHashMap<>();
        mandatory.forEach((c, m) -> out.put(c, new CategoryInfo(m, channels.get(c))));
        return out;
    }

    private Map<String, Stored> stored(UUID tenant, UUID user) {
        Map<String, Stored> out = new LinkedHashMap<>();
        jdbc.sql("""
                        select category, channels, digest from core.notification_preference
                         where tenant_id = :t and user_id = :u""")
                .param("t", tenant).param("u", user)
                .query((rs, n) -> {
                    String[] ch = (String[]) rs.getArray(2).getArray();
                    out.put(rs.getString(1), new Stored(new LinkedHashSet<>(List.of(ch)), rs.getBoolean(3)));
                    return null;
                }).list();
        return out;
    }

    private static LocalTime time(java.sql.Time t) {
        return t == null ? null : t.toLocalTime();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return Optional.ofNullable(TenantContext.current().userAccountId()).orElseThrow(() -> new ApiException(
                HttpStatus.FORBIDDEN, "no-user-account", "Notification preferences need a tenant user account"));
    }
}
