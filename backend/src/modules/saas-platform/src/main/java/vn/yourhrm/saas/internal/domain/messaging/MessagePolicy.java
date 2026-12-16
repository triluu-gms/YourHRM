package vn.yourhrm.saas.internal.domain.messaging;

import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * The sending rules of the messaging channels (BR-SAAS-066; D-dev4-09/10 [verify-legal], Decree 91/2020 on spam
 * messages): TRANSACTIONAL notifications only, no promotional wording, a sending window in Vietnam time (OTP exempt),
 * a generic text for push, masked destinations in the log.
 */
public final class MessagePolicy {

    public static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Suppression reasons (recorded on the message and reported to Core). */
    public static final String CHANNEL_DISABLED = "channel-disabled";
    public static final String NOT_TRANSACTIONAL = "not-transactional";
    public static final String PROMOTIONAL_CONTENT = "promotional-content";
    public static final String OPTED_OUT = "opted-out";
    public static final String NO_MOBILE_NUMBER = "no-mobile-number";
    public static final String NO_PUSH_DEVICE = "no-push-device";

    /** Notification categories that are not transactional (announcements and the like). */
    private static final Set<String> NON_TRANSACTIONAL = Set.of("ANNOUNCEMENT", "MARKETING", "NEWS", "PROMOTION");

    /** Basic promotional wording, compared without diacritics (Decree 91/2020 advertising messages). */
    private static final List<String> PROMOTIONAL = List.of("khuyen mai", "giam gia", "uu dai", "quang cao",
            "mua ngay", "qua tang", "trung thuong", "promotion", "discount", "sale off", "voucher", "coupon",
            "free gift");

    private MessagePolicy() {
    }

    public static boolean transactional(String category) {
        return category == null || !NON_TRANSACTIONAL.contains(category.toUpperCase(Locale.ROOT));
    }

    public static boolean promotional(String text) {
        if (text == null) {
            return false;
        }
        String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT).replace('đ', 'd'), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("\\s+", " ");
        return PROMOTIONAL.stream().anyMatch(plain::contains);
    }

    /**
     * When a message may go out: empty when {@code now} is inside {@code [start, end)} Vietnam time, else the next
     * opening of the window.
     */
    public static Optional<Instant> nextOpening(Instant now, LocalTime start, LocalTime end) {
        ZonedDateTime local = now.atZone(VIETNAM);
        LocalTime t = local.toLocalTime();
        if (!t.isBefore(start) && t.isBefore(end)) {
            return Optional.empty();
        }
        ZonedDateTime opening = local.with(start).withSecond(0).withNano(0);
        if (!t.isBefore(end)) {
            opening = opening.plusDays(1);
        }
        return Optional.of(opening.toInstant());
    }

    /** The push text: never the notification's own text (D-dev4-09). */
    public static String genericPushText(String locale) {
        return locale != null && locale.toLowerCase(Locale.ROOT).startsWith("en")
                ? "You have a new notification in YourHRM" : "Bạn có thông báo mới trên YourHRM";
    }

    /** ******6789 (last four digits). */
    public static String maskNumber(String number) {
        if (number == null || number.length() < 4) {
            return "***";
        }
        return "*".repeat(Math.max(3, number.length() - 4)) + number.substring(number.length() - 4);
    }

    /** A phone number in a form providers accept: digits with an optional leading +, 8..15 digits. */
    public static Optional<String> normalisePhone(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String s = raw.replaceAll("[\\s.()-]", "");
        return s.matches("\\+?[0-9]{8,15}") ? Optional.of(s) : Optional.empty();
    }
}
