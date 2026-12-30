package vn.yourhrm.saas.internal.application.messaging;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SmsSender;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider.Descriptor;
import vn.yourhrm.saas.internal.domain.messaging.MessagePolicy;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.SecretEnvelope;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.Channel;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.Message;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.NewMessage;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.OptOut;
import vn.yourhrm.shared.common.delivery.ContactPhones;
import vn.yourhrm.shared.common.delivery.EmailDeliveryReports;
import vn.yourhrm.shared.common.delivery.MessageDeliveryAdapter;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The messaging channels SMS brandname, Zalo ZNS and push (BR-SAAS-066; D-dev4-09/10/11 [verify-legal]).
 * <ul>
 * <li>Tenant Admin: per channel the provider, on/off (push off = the tenant's push switch), brandname / OA id and the
 * declaration that it is registered, credentials (envelope-encrypted, never returned), the notification events
 * carried and the sending window (default 07:00–21:00 Vietnam time, never hard-coded in the rules).</li>
 * <li>Queueing ({@link #enqueue}): a message is SUPPRESSED at once, with the reason, when the channel is off, the
 * notification is not transactional, the text is promotional, or the user opted out of a non-mandatory category;
 * else it waits (window) and the worker sends it.</li>
 * <li>Sending ({@link #prepare} → provider → {@link #complete}): the number comes from {@link ContactPhones} at send
 * time (no number: SUPPRESSED); push sends a generic text and the deep link only to the user's devices; the content
 * is erased when the message is final; the outcome is reported to Core ({@link EmailDeliveryReports}).</li>
 * </ul>
 */
@Service
public class MessagingService {

    public static final List<String> CHANNELS = List.of("SMS", "ZALO_ZNS", "PUSH");
    public static final Set<String> PURPOSES = Set.of("NOTIFICATION", SmsSender.OTP, SmsSender.TRANSACTIONAL);

    public record ChannelView(String channel, String providerCode, boolean enabled, String senderName,
            boolean senderRegistered, List<String> credentialFields, boolean credentialsComplete,
            List<String> eventCodes, String windowStart, String windowEnd, Instant updatedAt) {
    }

    public record ChannelChange(String providerCode, Boolean enabled, String senderName, Boolean senderRegistered,
            List<String> eventCodes, String windowStart, String windowEnd) {
    }

    public record MessageView(UUID id, String channel, String purpose, UUID deliveryId, UUID recipientUserId,
            String eventCode, String category, String recipientMasked, String status, String suppressedReason,
            String providerCode, String providerMessageId, int attempts, String lastError, Instant notBefore,
            Instant createdAt, Instant sentAt, Instant finishedAt) {
    }

    public record DeviceView(UUID id, String platform, Instant createdAt, Instant lastSeenAt) {
    }

    /** What the worker needs to call the provider outside any transaction. */
    public record Prepared(Message message, UUID jobId, MessagingProvider provider, String senderName,
            Map<String, String> credentials, List<Destination> destinations, String title, String text) {
    }

    /** A number, or a device token with its device id. */
    public record Destination(String to, UUID deviceId) {
    }

    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {
    };
    private static final int MAX_TEXT = 320;

    private final MessagingStore store;
    private final List<MessagingProvider> providers;
    private final SecretEnvelope envelope;
    private final ObjectProvider<ContactPhones> phones;
    private final ObjectProvider<EmailDeliveryReports> reports;
    private final JsonMapper json;

    public MessagingService(MessagingStore store, ObjectProvider<MessagingProvider> providers, SecretEnvelope envelope,
            ObjectProvider<ContactPhones> phones, ObjectProvider<EmailDeliveryReports> reports, JsonMapper json) {
        this.store = store;
        // none at all when the simulated providers are switched off and no live one exists (production, SAAS-P2C-09)
        this.providers = providers.orderedStream().toList();
        this.envelope = envelope;
        this.phones = phones;
        this.reports = reports;
        this.json = json;
    }

    // ================================================================================================ settings

    public List<Descriptor> providers() {
        return providers.stream().map(MessagingProvider::descriptor).toList();
    }

    @SaasTransactional(readOnly = true)
    public List<ChannelView> channels() {
        Map<String, Channel> rows = store.channels().stream()
                .collect(Collectors.toMap(Channel::channel, c -> c));
        return CHANNELS.stream().map(ch -> view(ch, rows.get(ch))).toList();
    }

    @SaasTransactional
    public ChannelView updateChannel(String channel, ChannelChange ch) {
        String c = channel(channel);
        if (ch == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        Channel cur = store.channel(c).orElse(null);
        String providerCode = ch.providerCode() != null ? ch.providerCode()
                : cur != null ? cur.providerCode() : defaultProvider(c).code();
        Descriptor d = provider(c, providerCode).descriptor();
        if (!"PUSH".equals(c) && !"VN".equals(d.dataResidency())) {
            // a phone number is personal data: SMS / ZNS go through providers hosted in Vietnam only
            throw ApiException.unprocessable("provider-outside-vn", "SMS and Zalo providers must be hosted in Vietnam");
        }
        boolean enabled = ch.enabled() != null ? ch.enabled() : cur != null && cur.enabled();
        String sender = ch.senderName() != null ? blankToNull(ch.senderName()) : cur == null ? null : cur.senderName();
        boolean registered = ch.senderRegistered() != null ? ch.senderRegistered()
                : cur != null && cur.senderRegistered();
        List<String> events = ch.eventCodes() != null ? eventCodes(ch.eventCodes())
                : cur == null ? List.of() : cur.eventCodes();
        LocalTime start = ch.windowStart() != null ? time(ch.windowStart())
                : cur == null ? LocalTime.of(7, 0) : cur.windowStart();
        LocalTime end = ch.windowEnd() != null ? time(ch.windowEnd()) : cur == null ? LocalTime.of(21, 0)
                : cur.windowEnd();
        if (!start.isBefore(end)) {
            throw ApiException.unprocessable("invalid-window", "The sending window must start before it ends");
        }
        if (sender != null && sender.length() > 40) {
            throw ApiException.unprocessable("invalid-sender", "The sender name has at most 40 characters");
        }
        if (enabled) {
            if ("SMS".equals(c) && (sender == null || !registered)) {
                throw ApiException.unprocessable("sender-not-registered",
                        "SMS needs a brandname declared as registered (Decree 91/2020)");
            }
            if ("ZALO_ZNS".equals(c) && sender == null) {
                throw ApiException.unprocessable("sender-required", "Zalo ZNS needs the OA id");
            }
            boolean sameProvider = cur != null && cur.providerCode().equals(providerCode);
            List<String> set = sameProvider ? cur.credentialFields() : List.of();
            if (!complete(d, set)) {
                throw ApiException.unprocessable("credentials-incomplete",
                        "Enter the provider credentials before switching the channel on");
            }
        }
        store.saveChannel(TenantContext.current().tenantId(), c, providerCode, enabled, sender, registered, events,
                start, end, TenantContext.current().userAccountId());
        return view(c, store.channel(c).orElseThrow());
    }

    /** Replaces the provider credentials by {@code values} merged over the current ones (blank removes a field). */
    @SaasTransactional
    public ChannelView setCredentials(String channel, Map<String, String> values) {
        String c = channel(channel);
        Channel cur = store.channel(c).orElse(null);
        Descriptor d = provider(c, cur == null ? defaultProvider(c).code() : cur.providerCode()).descriptor();
        Set<String> allowed = d.credentialFields().stream().map(Field::name).collect(Collectors.toSet());
        if (values == null || values.isEmpty()) {
            throw ApiException.unprocessable("credentials-required", "At least one credential field is required");
        }
        for (String k : values.keySet()) {
            if (!allowed.contains(k)) {
                throw ApiException.unprocessable("unknown-credential-field", "Unknown credential field " + k,
                        Map.of("field", k));
            }
        }
        Map<String, String> merged = new LinkedHashMap<>(credentialsOf(c));
        values.forEach((k, v) -> {
            if (v == null || v.isBlank()) {
                merged.remove(k);
            } else {
                merged.put(k, v.strip());
            }
        });
        UUID tenant = TenantContext.current().tenantId();
        store.setCredentials(tenant, c, d.code(), merged.isEmpty() ? null
                : envelope.seal(tenant, credentialsContext(c), json.writeValueAsString(merged)),
                List.copyOf(merged.keySet()), TenantContext.current().userAccountId());
        return view(c, store.channel(c).orElseThrow());
    }

    @SaasTransactional(readOnly = true)
    public List<MessageView> messages(String channel, String status, int limit) {
        return store.messages(channel == null ? null : channel(channel), status, Math.max(1, Math.min(limit, 500)))
                .stream().map(MessagingService::view).toList();
    }

    // ================================================================================================ queueing

    @SaasTransactional(readOnly = true)
    public Set<String> channelsFor(String eventCode) {
        return store.enabledChannelsFor(eventCode);
    }

    /** A notification of Core for one channel (tenant context bound). */
    @SaasTransactional
    public MessageDeliveryAdapter.Enqueued enqueue(UUID deliveryId, MessageDeliveryAdapter.Message m) {
        String c = channel(m.channel());
        Channel ch = store.channel(c).orElse(null);
        String text = "PUSH".equals(c) ? MessagePolicy.genericPushText(m.locale()) : truncate(m.title());
        String reason = ch == null || !ch.enabled() || !ch.eventCodes().contains(m.eventCode())
                ? MessagePolicy.CHANNEL_DISABLED
                : !MessagePolicy.transactional(m.category()) ? MessagePolicy.NOT_TRANSACTIONAL
                : MessagePolicy.promotional(text) ? MessagePolicy.PROMOTIONAL_CONTENT
                : !m.mandatory() && m.category() != null && m.recipientUserId() != null
                        && store.optedOut(m.recipientUserId(), c, m.category()) ? MessagePolicy.OPTED_OUT
                : null;
        UUID id = Ids.newId();
        UUID tenant = TenantContext.current().tenantId();
        Instant notBefore = reason == null && !"PUSH".equals(c)
                ? MessagePolicy.nextOpening(Instant.now(), ch.windowStart(), ch.windowEnd()).orElse(null) : null;
        UUID job = store.insert(new NewMessage(tenant, id, c, "NOTIFICATION", deliveryId, m.recipientUserId(),
                m.employmentId(), m.eventCode(), m.category(), m.locale(), m.deepLink(),
                reason == null ? sealContent(tenant, id, null, text) : null, null, reason), notBefore);
        return reason == null ? MessageDeliveryAdapter.Enqueued.queued(job)
                : MessageDeliveryAdapter.Enqueued.suppressed(reason);
    }

    /** {@link SmsSender} through the tenant's SMS channel (tenant context bound). */
    @SaasTransactional
    public SmsSender.Result enqueueSms(SmsSender.Sms sms) {
        String purpose = smsPurpose(sms.purpose());
        String phone = MessagePolicy.normalisePhone(sms.phone())
                .orElseThrow(() -> ApiException.unprocessable("invalid-phone", "The phone number is not valid"));
        String text = smsText(sms.text());
        Channel ch = store.channel("SMS").orElse(null);
        String reason = ch == null || !ch.enabled() ? MessagePolicy.CHANNEL_DISABLED
                : MessagePolicy.promotional(text) ? MessagePolicy.PROMOTIONAL_CONTENT : null;
        UUID id = Ids.newId();
        UUID tenant = TenantContext.current().tenantId();
        Instant notBefore = reason == null && !SmsSender.OTP.equals(purpose)
                ? MessagePolicy.nextOpening(Instant.now(), ch.windowStart(), ch.windowEnd()).orElse(null) : null;
        store.insert(new NewMessage(tenant, id, "SMS", purpose, null, null, null, null, null, null, null,
                reason == null ? sealContent(tenant, id, phone, text) : null, MessagePolicy.maskNumber(phone),
                reason), notBefore);
        return new SmsSender.Result(id, reason == null ? "QUEUED" : "SUPPRESSED", reason);
    }

    static String smsPurpose(String purpose) {
        if (!SmsSender.OTP.equals(purpose) && !SmsSender.TRANSACTIONAL.equals(purpose)) {
            throw ApiException.unprocessable("invalid-purpose", "An SMS is OTP or TRANSACTIONAL");
        }
        return purpose;
    }

    static String smsText(String text) {
        if (text == null || text.isBlank() || text.length() > MAX_TEXT) {
            throw ApiException.unprocessable("invalid-text", "A text of at most " + MAX_TEXT + " characters");
        }
        return text.strip();
    }

    // ================================================================================================ self service

    @SaasTransactional(readOnly = true)
    public List<OptOut> myOptOuts() {
        return store.optOuts(me());
    }

    @SaasTransactional
    public List<OptOut> replaceMyOptOuts(List<OptOut> optOuts) {
        List<OptOut> clean = new ArrayList<>();
        for (OptOut o : optOuts == null ? List.<OptOut>of() : optOuts) {
            String category = o.category() == null ? "" : o.category().strip().toUpperCase(Locale.ROOT);
            if (!category.matches("[A-Z][A-Z_]{1,40}")) {
                throw ApiException.unprocessable("invalid-category", "Unknown category " + o.category());
            }
            clean.add(new OptOut(channel(o.channel()), category));
        }
        store.replaceOptOuts(TenantContext.current().tenantId(), me(), clean);
        return store.optOuts(me());
    }

    @SaasTransactional
    public DeviceView registerDevice(String platform, String token) {
        String p = platform == null ? "" : platform.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("ANDROID", "IOS", "WEB").contains(p)) {
            throw ApiException.unprocessable("invalid-platform", "platform is ANDROID, IOS or WEB");
        }
        if (token == null || token.isBlank() || token.length() > 4096) {
            throw ApiException.unprocessable("invalid-token", "A device token is required");
        }
        UUID tenant = TenantContext.current().tenantId();
        UUID id = store.registerDevice(tenant, me(), p, envelope.seal(tenant, deviceContext(tenant),
                token.strip()), sha256(token.strip()));
        return store.devices(me()).stream().filter(d -> d.id().equals(id)).findFirst()
                .map(d -> new DeviceView(d.id(), d.platform(), d.createdAt(), d.lastSeenAt())).orElseThrow();
    }

    @SaasTransactional
    public void revokeDevice(UUID id) {
        if (!store.revokeDevice(id, me())) {
            throw ApiException.notFound("push device", id);
        }
    }

    /** Whether the tenant switched the channel on (any signed-in user may know it: it decides what their device offers). */
    @SaasTransactional(readOnly = true)
    public boolean channelEnabled(String channel) {
        return store.channel(channel(channel)).map(Channel::enabled).orElse(false);
    }

    @SaasTransactional(readOnly = true)
    public List<DeviceView> myDevices() {
        return store.devices(me()).stream().map(d -> new DeviceView(d.id(), d.platform(), d.createdAt(),
                d.lastSeenAt())).toList();
    }

    // ================================================================================================ sending

    /**
     * The worker's first step (tenant context of the job): empty when the message is not to be sent now (finished,
     * suppressed now, or waiting for the window; the job is settled here).
     */
    @SaasTransactional
    public Optional<Prepared> prepare(UUID messageId, UUID jobId) {
        UUID tenant = TenantContext.current().tenantId();
        Message m = store.message(messageId).orElse(null);
        if (m == null || !"QUEUED".equals(m.status())) {
            store.finishJob(tenant, jobId, "SUCCEEDED", null);
            return Optional.empty();
        }
        Channel ch = store.channel(m.channel()).orElse(null);
        if (ch == null || !ch.enabled()) {
            suppress(m, jobId, MessagePolicy.CHANNEL_DISABLED);
            return Optional.empty();
        }
        if (!SmsSender.OTP.equals(m.purpose()) && !"PUSH".equals(m.channel())) {
            Optional<Instant> opening = MessagePolicy.nextOpening(Instant.now(), ch.windowStart(), ch.windowEnd());
            if (opening.isPresent()) {
                store.waitForWindow(messageId, opening.get());
                store.retryJob(tenant, jobId, opening.get(), "outside the sending window", true);
                return Optional.empty();
            }
        }
        Map<String, String> content = store.content(messageId)
                .map(b -> json.readValue(envelope.open(tenant, contentContext(messageId), b), STRINGS))
                .orElse(Map.of());
        List<Destination> to = new ArrayList<>();
        if (content.get("to") != null) {
            to.add(new Destination(content.get("to"), null));
        } else if ("PUSH".equals(m.channel())) {
            for (MessagingStore.Token t : store.tokens(m.recipientUserId())) {
                to.add(new Destination(envelope.open(tenant, deviceContext(tenant), t.tokenEnc()), t.deviceId()));
            }
            if (to.isEmpty()) {
                suppress(m, jobId, MessagePolicy.NO_PUSH_DEVICE);
                return Optional.empty();
            }
        } else {
            Optional<String> phone = m.employmentId() == null ? Optional.empty()
                    : phones.getIfAvailable(() -> UnknownContactPhones.INSTANCE).mobile(tenant, m.employmentId())
                            .flatMap(MessagePolicy::normalisePhone);
            if (phone.isEmpty()) {
                suppress(m, jobId, MessagePolicy.NO_MOBILE_NUMBER);
                return Optional.empty();
            }
            to.add(new Destination(phone.get(), null));
        }
        MessagingProvider provider = provider(m.channel(), ch.providerCode());
        return Optional.of(new Prepared(m, jobId, provider, "PUSH".equals(m.channel()) ? null : ch.senderName(),
                credentialsOf(m.channel()), to, "YourHRM", content.getOrDefault("text", "")));
    }

    /** Calls the provider for every destination (no transaction held). */
    public static Outcome call(Prepared p) {
        String providerId = null;
        String error = null;
        boolean permanent = false;
        List<UUID> deadDevices = new ArrayList<>();
        for (Destination d : p.destinations()) {
            try {
                String id = p.provider().send(new MessagingProvider.Outgoing(d.to(), p.senderName(), p.title(),
                        p.text(), p.message().deepLink(), p.credentials()));
                providerId = providerId == null ? id : providerId;
            } catch (MessagingProvider.PermanentFailure e) {
                error = e.getMessage();
                permanent = true;
                if (d.deviceId() != null) {
                    deadDevices.add(d.deviceId());
                }
            } catch (RuntimeException e) {
                error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
            }
        }
        String masked = p.destinations().size() == 1 && p.destinations().get(0).deviceId() == null
                ? MessagePolicy.maskNumber(p.destinations().get(0).to()) : p.destinations().size() + " device(s)";
        return new Outcome(providerId, providerId == null ? truncateError(error) : null,
                providerId == null && permanent, masked, List.copyOf(deadDevices));
    }

    /** The provider's answer: {@code providerMessageId} set = sent (to at least one device). */
    public record Outcome(String providerMessageId, String error, boolean permanent, String recipientMasked,
            List<UUID> deadDevices) {
    }

    /**
     * The worker's last step: SENT, or a failed attempt (retried until {@code maxAttempts}, then FAILED); the content
     * is erased when final and Core gets the outcome. Returns the instant of the next attempt, or null when final.
     */
    @SaasTransactional
    public Instant complete(Prepared p, Outcome o, int maxAttempts, java.time.Duration backoff) {
        UUID tenant = TenantContext.current().tenantId();
        Message m = p.message();
        o.deadDevices().forEach(store::revokeDevice);
        String provider = p.provider().descriptor().code();
        if (o.providerMessageId() != null) {
            store.finish(m.id(), "SENT", null, provider, o.providerMessageId(), o.recipientMasked(), null);
            store.finishJob(tenant, p.jobId(), "SUCCEEDED", null);
            report(m, "SENT", o.providerMessageId(), null);
            return null;
        }
        if (o.permanent() || m.attempts() + 1 >= maxAttempts) {
            store.finish(m.id(), "FAILED", null, provider, null, o.recipientMasked(), o.error());
            store.finishJob(tenant, p.jobId(), "DEAD", o.error());
            report(m, "FAILED", null, o.error());
            return null;
        }
        Instant next = Instant.now().plus(backoff.multipliedBy(1L << Math.min(m.attempts(), 10)));
        store.attemptFailed(m.id(), o.error());
        store.retryJob(tenant, p.jobId(), next, o.error(), false);
        return next;
    }

    private void suppress(Message m, UUID jobId, String reason) {
        store.finish(m.id(), "SUPPRESSED", reason, null, null, null, null);
        store.finishJob(TenantContext.current().tenantId(), jobId, "SUCCEEDED", null);
        report(m, "SUPPRESSED", null, reason);
    }

    private void report(Message m, String status, String providerMessageId, String error) {
        if (m.deliveryId() == null) {
            return;
        }
        EmailDeliveryReports r = reports.getIfAvailable();
        if (r != null) {
            r.report(m.deliveryId(), status, providerMessageId, error);
        }
    }

    // ================================================================================================ helpers

    MessagingProvider provider(String channel, String code) {
        return providers.stream().filter(p -> p.descriptor().code().equals(code)
                && p.descriptor().channel().equals(channel)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("unknown-provider", "Unknown " + channel
                        + " provider " + code));
    }

    MessagingProvider providerByCode(String code) {
        return providers.stream().filter(p -> p.descriptor().code().equals(code)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Unknown messaging provider " + code));
    }

    private Descriptor defaultProvider(String channel) {
        return providers.stream().map(MessagingProvider::descriptor).filter(d -> d.channel().equals(channel))
                .findFirst().orElseThrow(() -> new IllegalStateException("No " + channel + " provider"));
    }

    private ChannelView view(String channel, Channel c) {
        if (c == null) {
            Descriptor d = defaultProvider(channel);
            return new ChannelView(channel, d.code(), false, null, false, List.of(), complete(d, List.of()),
                    List.of(), "07:00", "21:00", null);
        }
        Descriptor d = providers.stream().map(MessagingProvider::descriptor)
                .filter(x -> x.code().equals(c.providerCode())).findFirst().orElse(null);
        return new ChannelView(channel, c.providerCode(), c.enabled(), c.senderName(), c.senderRegistered(),
                c.credentialFields(), d != null && complete(d, c.credentialFields()), c.eventCodes(),
                c.windowStart().toString(), c.windowEnd().toString(), c.updatedAt());
    }

    private static MessageView view(Message m) {
        return new MessageView(m.id(), m.channel(), m.purpose(), m.deliveryId(), m.recipientUserId(), m.eventCode(),
                m.category(), m.recipientMasked(), m.status(), m.suppressedReason(), m.providerCode(),
                m.providerMessageId(), m.attempts(), m.lastError(), m.notBefore(), m.createdAt(), m.sentAt(),
                m.finishedAt());
    }

    private static boolean complete(Descriptor d, List<String> set) {
        return d.credentialFields().stream().filter(Field::required).allMatch(f -> set.contains(f.name()));
    }

    private Map<String, String> credentialsOf(String channel) {
        byte[] sealed = store.credentials(channel).orElse(null);
        return sealed == null ? Map.of() : json.readValue(envelope.open(TenantContext.current().tenantId(),
                credentialsContext(channel), sealed), STRINGS);
    }

    private byte[] sealContent(UUID tenant, UUID messageId, String to, String text) {
        Map<String, String> c = new LinkedHashMap<>();
        if (to != null) {
            c.put("to", to);
        }
        c.put("text", text);
        return envelope.seal(tenant, contentContext(messageId), json.writeValueAsString(c));
    }

    static String channel(String channel) {
        String c = channel == null ? "" : channel.strip().toUpperCase(Locale.ROOT);
        if (!CHANNELS.contains(c)) {
            throw ApiException.unprocessable("invalid-channel", "channel is SMS, ZALO_ZNS or PUSH");
        }
        return c;
    }

    private static List<String> eventCodes(List<String> codes) {
        List<String> out = new ArrayList<>();
        for (String code : codes) {
            String c = code == null ? "" : code.strip();
            if (!c.matches("[a-z]{2,10}\\.[A-Za-z][A-Za-z0-9_.]{1,80}")) {
                throw ApiException.unprocessable("invalid-event-code", "Unknown notification event " + code);
            }
            if (!out.contains(c)) {
                out.add(c);
            }
        }
        return out;
    }

    private static LocalTime time(String text) {
        try {
            return LocalTime.parse(text.strip());
        } catch (DateTimeParseException e) {
            throw ApiException.unprocessable("invalid-window", "Times are written HH:mm");
        }
    }

    private static UUID me() {
        UUID u = TenantContext.current().userAccountId();
        if (u == null) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "user-required", "A signed-in user is required");
        }
        return u;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String truncate(String s) {
        String t = s == null ? "" : s.strip();
        return t.length() > MAX_TEXT ? t.substring(0, MAX_TEXT) : t;
    }

    private static String truncateError(String s) {
        return s == null ? "failed" : s.length() > 500 ? s.substring(0, 500) : s;
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String credentialsContext(String channel) {
        return "saas.messaging_channel|" + channel + "|credentials";
    }

    private static String contentContext(UUID messageId) {
        return "saas.message|" + messageId + "|content";
    }

    private static String deviceContext(UUID tenant) {
        return "saas.push_device|" + tenant + "|token";
    }
}
