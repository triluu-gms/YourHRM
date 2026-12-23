package vn.yourhrm.recruitment.internal.hire;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Pure rules of the pre-boarding checklist (BR-REC-048, C-02, C-13): format checks of the values the candidate enters
 * and the default checklist. Messages never echo the value (P3).
 */
public final class PreboardingRules {

    private PreboardingRules() {
    }

    /** CCCD: 12 digits (Identification Law 2023) [verify-legal]. */
    static final Pattern CCCD = Pattern.compile("^\\d{12}$");
    /** Passport: 6-9 letters / digits. */
    static final Pattern PASSPORT = Pattern.compile("^[A-Z0-9]{6,9}$");
    /**
     * Personal tax code: 10 digits, 10 + "-" + 3 digits (dependent unit), or the 12-digit personal id used as tax code
     * from 2025 (Circular 86/2024) [verify-legal].
     */
    static final Pattern TAX_CODE = Pattern.compile("^(\\d{10}|\\d{10}-\\d{3}|\\d{12})$");
    /** Social-insurance number (mã số BHXH): 10 digits. */
    static final Pattern SI_NUMBER = Pattern.compile("^\\d{10}$");
    /** Bank account number: 6-19 digits. */
    static final Pattern BANK_ACCOUNT = Pattern.compile("^\\d{6,19}$");
    /** Words that may never be a checklist item (C-02: no deposit, no original papers). */
    static final Pattern FORBIDDEN_ITEM = Pattern.compile("(DEPOSIT|ORIGINAL|DAT_COC|BAN_GOC)");

    /** Value kinds of {@code rec.preboarding_item_type.value_kind}. */
    public static final List<String> KINDS = List.of("CCCD", "PASSPORT", "TAX_CODE", "SI_NUMBER", "BANK_ACCOUNT",
            "TEXT", "DATE", "NONE");
    public static final List<String> GROUPS = List.of("PERSON", "STATUTORY", "BANK", "DOCUMENTS");

    /** A checklist item definition. */
    public record ItemType(String code, String nameVi, String nameEn, String valueKind, String handoffGroup,
            boolean requiresDocument, boolean mandatory, boolean sensitive, boolean enabled, String legalBasisNote,
            int sortOrder) {
    }

    /** The default checklist a tenant starts with (editable afterwards); the judicial record is OFF (C-13). */
    public static List<ItemType> defaults() {
        return List.of(
                new ItemType("CCCD", "Căn cước công dân", "Citizen ID (CCCD)", "CCCD", "PERSON", true, true, true,
                        true, null, 10),
                new ItemType("TAX_CODE", "Mã số thuế cá nhân", "Personal tax code", "TAX_CODE", "STATUTORY", false,
                        true, false, true, null, 20),
                new ItemType("SI_NUMBER", "Mã số BHXH", "Social insurance number", "SI_NUMBER", "STATUTORY", false,
                        false, false, true, null, 30),
                new ItemType("BANK_ACCOUNT", "Tài khoản ngân hàng", "Bank account", "BANK_ACCOUNT", "BANK", false,
                        true, false, true, null, 40),
                new ItemType("PERMANENT_ADDRESS", "Địa chỉ thường trú", "Permanent address", "TEXT", "PERSON", false,
                        true, false, true, null, 50),
                new ItemType("DEPENDANTS", "Người phụ thuộc giảm trừ gia cảnh", "Dependants for PIT", "TEXT",
                        "STATUTORY", false, false, false, true, null, 60),
                new ItemType("DEGREE", "Bản sao bằng cấp", "Degree (copy)", "NONE", "DOCUMENTS", true, false, false,
                        true, null, 70),
                new ItemType("HEALTH_CERT", "Giấy khám sức khỏe", "Health certificate", "NONE", "DOCUMENTS", true,
                        true, true, true, null, 80),
                new ItemType("PHOTO", "Ảnh chân dung", "Photo", "NONE", "DOCUMENTS", true, false, false, true, null,
                        90),
                new ItemType("JUDICIAL_RECORD", "Phiếu lý lịch tư pháp", "Judicial record", "NONE", "DOCUMENTS", true,
                        false, true, false, null, 100));
    }

    /**
     * Checks a definition; returns the problem code or null. C-02: no deposit / original item; C-13: the judicial
     * record needs a legal-basis note to be enabled.
     */
    public static String checkType(ItemType t) {
        if (t.code() == null || !t.code().matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            return "invalid-item-code";
        }
        if (FORBIDDEN_ITEM.matcher(t.code()).find()) {
            return "deposit-or-original-not-allowed";
        }
        if (!KINDS.contains(t.valueKind()) || !GROUPS.contains(t.handoffGroup())) {
            return "invalid-item-kind";
        }
        if ("NONE".equals(t.valueKind()) && !t.requiresDocument()) {
            return "item-collects-nothing";
        }
        if ("JUDICIAL_RECORD".equals(t.code()) && t.enabled()
                && (t.legalBasisNote() == null || t.legalBasisNote().isBlank())) {
            return "judicial-record-needs-legal-basis";
        }
        return null;
    }

    /** Media types a scan may have (C-02: scans only, D-rec-dev4-03). */
    public static final List<String> SCAN_MEDIA = List.of("application/pdf", "image/jpeg", "image/png");
    /** Largest scan the Core document type accepts ({@code REC_CANDIDATE_SENSITIVE}: 10 MB). */
    public static final long SCAN_MAX_BYTES = 10L * 1024 * 1024;

    /** Upload limits of a checklist item's scans (D-rec-dev4-03). */
    public record ScanLimits(int maxFiles, long maxBytes, List<String> mediaTypes) {
    }

    /** The limits a checklist item starts with (also the database defaults). */
    public static final ScanLimits DEFAULT_SCAN_LIMITS = new ScanLimits(3, 5L * 1024 * 1024, SCAN_MEDIA);

    /** Checks upload limits; returns the problem code or null. */
    public static String checkLimits(ScanLimits l) {
        if (l.maxFiles() < 1 || l.maxFiles() > 10 || l.maxBytes() < 1024 || l.maxBytes() > SCAN_MAX_BYTES) {
            return "invalid-scan-limits";
        }
        if (l.mediaTypes() == null || l.mediaTypes().isEmpty() || !SCAN_MEDIA.containsAll(l.mediaTypes())) {
            return "invalid-scan-media-type";
        }
        return null;
    }

    /**
     * The candidate file type of a scan of a checklist item: the item code when it is a file type itself (DEGREE,
     * HEALTH_CERT, PHOTO, JUDICIAL_RECORD, CERTIFICATE), ID_SCAN for identity documents, else OTHER.
     */
    static String scanFileType(String itemCode, String valueKind) {
        if (List.of("DEGREE", "CERTIFICATE", "HEALTH_CERT", "PHOTO", "JUDICIAL_RECORD", "ID_SCAN").contains(itemCode)) {
            return itemCode;
        }
        return List.of("CCCD", "PASSPORT").contains(valueKind) ? "ID_SCAN" : "OTHER";
    }

    /**
     * Validates and normalises a value of {@code kind}; {@code details} carries the extra bank fields
     * ({@code bankCode}, {@code branchName}, {@code holderName}). Returns the normalised fields to encrypt.
     *
     * @throws IllegalArgumentException with a problem code (never the value)
     */
    public static Map<String, String> normalise(String kind, String value, Map<String, String> details) {
        String v = value == null ? null : value.replaceAll("\\s", "");
        Map<String, String> out = new LinkedHashMap<>();
        switch (kind) {
            case "CCCD" -> require(v != null && CCCD.matcher(v).matches(), "invalid-cccd");
            case "PASSPORT" -> {
                v = v == null ? null : v.toUpperCase();
                require(v != null && PASSPORT.matcher(v).matches(), "invalid-passport");
            }
            case "TAX_CODE" -> require(v != null && TAX_CODE.matcher(v).matches(), "invalid-tax-code");
            case "SI_NUMBER" -> require(v != null && SI_NUMBER.matcher(v).matches(), "invalid-si-number");
            case "BANK_ACCOUNT" -> {
                require(v != null && BANK_ACCOUNT.matcher(v).matches(), "invalid-bank-account");
                String bank = details == null ? null : details.get("bankCode");
                String holder = details == null ? null : details.get("holderName");
                require(bank != null && !bank.isBlank(), "bank-code-required");
                require(holder != null && !holder.isBlank(), "holder-name-required");
                out.put("bankCode", bank.strip());
                if (details.get("branchName") != null && !details.get("branchName").isBlank()) {
                    out.put("branchName", details.get("branchName").strip());
                }
                out.put("holderName", holder.strip());
            }
            case "DATE" -> {
                try {
                    LocalDate.parse(value == null ? "" : value.strip());
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("invalid-date");
                }
                v = value.strip();
            }
            case "TEXT" -> {
                require(value != null && !value.isBlank() && value.length() <= 2000, "invalid-text");
                v = value.strip();
            }
            case "NONE" -> throw new IllegalArgumentException("item-takes-no-value");
            default -> throw new IllegalArgumentException("invalid-item-kind");
        }
        out.put("value", v);
        return out;
    }

    /** Display hint stored next to the ciphertext: last 4 of identifiers, nothing for free text. */
    static String hint(String kind, String normalisedValue) {
        return switch (kind) {
            case "CCCD", "PASSPORT", "TAX_CODE", "SI_NUMBER", "BANK_ACCOUNT" ->
                    normalisedValue.length() <= 4 ? normalisedValue : normalisedValue.substring(normalisedValue.length() - 4);
            default -> null;
        };
    }

    private static void require(boolean ok, String code) {
        if (!ok) {
            throw new IllegalArgumentException(code);
        }
    }
}
