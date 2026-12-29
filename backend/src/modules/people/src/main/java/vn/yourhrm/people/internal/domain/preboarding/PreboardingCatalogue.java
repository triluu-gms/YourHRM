package vn.yourhrm.people.internal.domain.preboarding;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The items a direct hire fills in on the pre-hire portal (BR-PPL-061) and the rules of an invitation. Recruitment's
 * pre-boarding ({@code rec.preboarding_item_type}) covers hires from an offer; this list mirrors its codes where they
 * overlap so the two portals ask the same things.
 */
public final class PreboardingCatalogue {

    public static final String TEXT = "TEXT";
    public static final String SENSITIVE = "SENSITIVE";
    public static final String DOCUMENT = "DOCUMENT";
    public static final String CONSENT = "CONSENT";

    /** Invitation statuses. */
    public static final String PREPARED = "PREPARED";
    public static final String OPEN = "OPEN";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String COMPLETED = "COMPLETED";
    public static final String EXPIRED = "EXPIRED";
    public static final String CANCELLED = "CANCELLED";

    /** Item statuses. */
    public static final String PENDING = "PENDING";
    public static final String ITEM_SUBMITTED = "SUBMITTED";
    public static final String VERIFIED = "VERIFIED";
    public static final String REJECTED = "REJECTED";
    public static final String WAIVED = "WAIVED";

    /** One item of the catalogue. */
    public record ItemType(String code, String kind, boolean mandatory, String nameVi, String nameEn) {
    }

    private static final Pattern PHONE = Pattern.compile("^\\+?[0-9][0-9 .-]{7,18}[0-9]$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]{1,64}@[^@\\s]{1,190}\\.[^@\\s]{2,}$");
    private static final Pattern SI_NO = Pattern.compile("^[0-9]{10}$");

    public static final List<ItemType> ITEMS = List.of(
            new ItemType("MOBILE", TEXT, true, "Số điện thoại di động", "Mobile phone"),
            new ItemType("PERSONAL_EMAIL", TEXT, true, "Email cá nhân", "Personal e-mail"),
            new ItemType("CURRENT_ADDRESS", TEXT, true, "Địa chỉ nơi ở hiện tại", "Current address"),
            new ItemType("EMERGENCY_CONTACT", TEXT, false, "Người liên hệ khẩn cấp (tên, quan hệ, điện thoại)",
                    "Emergency contact (name, relationship, phone)"),
            new ItemType("SI_NUMBER", SENSITIVE, false, "Mã số BHXH (nếu đã có)", "Social insurance number (if any)"),
            new ItemType("ID_SCAN", DOCUMENT, true, "Ảnh chụp CCCD / hộ chiếu", "Scan of the ID card / passport"),
            new ItemType("PHOTO", DOCUMENT, true, "Ảnh thẻ", "ID photo"),
            new ItemType("CV_FORM", DOCUMENT, false, "Sơ yếu lý lịch", "Personal history form (CV)"),
            new ItemType("DEGREE", DOCUMENT, false, "Bằng cấp, chứng chỉ", "Degrees and certificates"),
            new ItemType("HEALTH_CERT", DOCUMENT, true, "Giấy khám sức khỏe", "Health certificate"),
            new ItemType("PRIVACY_CONSENT", CONSENT, true,
                    "Xác nhận đã đọc thông báo xử lý dữ liệu cá nhân (Nghị định 13/2023)",
                    "Acknowledgement of the personal-data processing notice (Decree 13/2023)"));

    private static final Map<String, ItemType> BY_CODE = ITEMS.stream()
            .collect(Collectors.toUnmodifiableMap(ItemType::code, i -> i));

    private PreboardingCatalogue() {
    }

    public static Optional<ItemType> find(String code) {
        return Optional.ofNullable(code == null ? null : BY_CODE.get(code));
    }

    /**
     * Normalises and validates a typed value of a TEXT / SENSITIVE item; throws {@link IllegalArgumentException} with a
     * message for the new hire.
     */
    public static String validate(ItemType type, String raw) {
        String v = raw == null ? "" : raw.strip();
        if (v.isEmpty()) {
            throw new IllegalArgumentException("A value is required");
        }
        switch (type.code()) {
            case "MOBILE" -> {
                if (!PHONE.matcher(v).matches()) {
                    throw new IllegalArgumentException("Not a valid phone number");
                }
                return v.replaceAll("[ .-]", "");
            }
            case "PERSONAL_EMAIL" -> {
                if (!EMAIL.matcher(v).matches()) {
                    throw new IllegalArgumentException("Not a valid e-mail address");
                }
                return v.toLowerCase(java.util.Locale.ROOT);
            }
            case "SI_NUMBER" -> {
                String d = v.replace(" ", "");
                if (!SI_NO.matcher(d).matches()) {
                    throw new IllegalArgumentException("The social insurance number has 10 digits");
                }
                return d;
            }
            default -> {
                if (v.length() > 1000) {
                    throw new IllegalArgumentException("At most 1000 characters");
                }
                return v;
            }
        }
    }

    /** Can the new hire still change an item in this status? */
    public static boolean editable(String itemStatus) {
        return PENDING.equals(itemStatus) || ITEM_SUBMITTED.equals(itemStatus) || REJECTED.equals(itemStatus);
    }

    /** Is the portal usable in this invitation status? */
    public static boolean portalOpen(String invitationStatus) {
        return OPEN.equals(invitationStatus) || SUBMITTED.equals(invitationStatus);
    }

    /** Item state needed to decide submission / completion. */
    public record ItemState(String code, boolean mandatory, String status) {
    }

    /** Every mandatory item was given (or HR settled it): the new hire may submit. */
    public static List<String> missingForSubmit(Collection<ItemState> items) {
        return items.stream().filter(ItemState::mandatory)
                .filter(i -> PENDING.equals(i.status()) || REJECTED.equals(i.status()))
                .map(ItemState::code).toList();
    }

    /** Every mandatory item is verified or waived: the invitation is complete. */
    public static boolean complete(Collection<ItemState> items) {
        return items.stream().filter(ItemState::mandatory)
                .allMatch(i -> VERIFIED.equals(i.status()) || WAIVED.equals(i.status()));
    }
}
