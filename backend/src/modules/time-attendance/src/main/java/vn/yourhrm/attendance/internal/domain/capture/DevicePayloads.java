package vn.yourhrm.attendance.internal.domain.capture;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import vn.yourhrm.attendance.internal.domain.punch.PunchParsing;

/**
 * Vendor adapters of the online device connector (BR-ATT-021): they turn what a terminal or its on-premise agent sends
 * into {@link DevicePunch}es. Pure functions, no I/O. An adapter never accepts biometric data (templates, photos):
 * lines carrying one are refused (NFR-ATT-008).
 *
 * <ul>
 * <li>{@link #ZKTECO_ADMS}: the ATTLOG table of ZKTeco's push protocol (ADMS / "iclock cdata"): one punch per line,
 * tab separated {@code PIN, yyyy-MM-dd HH:mm:ss, status, verify, workcode, ...}. Status 0 / 4 = in, 1 / 5 = out, others
 * unknown; verify 1 fingerprint, 15 face, 4 card, 0 / 3 password. The field order follows the public ADMS
 * descriptions and is {@code [high-uncertainty]} for firmware variants: verify on a real terminal.</li>
 * <li>{@link #GENERIC_JSON}: the batch format of YourHRM's own connector agent and of the public API: the items are
 * already split into fields by the caller.</li>
 * <li>{@link #FAKE}: test / demo adapter, one punch per line {@code enrolId,yyyy-MM-ddTHH:mm:ss[,IN|OUT]}.</li>
 * <li>{@link #HIKVISION_ISAPI} (P2C, BR-ATT-021 "a second vendor through the same port"): the JSON events of Hikvision
 * access-control / face terminals (ISAPI): the pushed event notification ({@code AccessControllerEvent} with
 * {@code dateTime}, alone, in an array or one per line) and the answer of the event search
 * ({@code AcsEvent.InfoList[]} with {@code time}). Person = {@code employeeNoString} (else {@code employeeNo});
 * {@code attendanceStatus} checkIn / breakIn / overtimeIn = in, checkOut / breakOut / overtimeOut = out; verify mode
 * from {@code currentVerifyMode}. Events without a person (door, alarm) are skipped. The device clock is the local part
 * of the ISO time (its offset is ignored: the device's registered time zone applies, as for the other adapters).
 * Field names follow the public ISAPI descriptions and are {@code [high-uncertainty]}: verify on a real terminal.</li>
 * </ul>
 */
public final class DevicePayloads {

    private DevicePayloads() {
    }

    public static final String ZKTECO_ADMS = "ZKTECO_ADMS";
    public static final String GENERIC_JSON = "GENERIC_JSON";
    public static final String FAKE = "FAKE";
    // P2C Dev3: second vendor adapter through the same connector port (BR-ATT-021)
    public static final String HIKVISION_ISAPI = "HIKVISION_ISAPI";
    public static final Set<String> ADAPTERS = Set.of(ZKTECO_ADMS, GENERIC_JSON, FAKE, HIKVISION_ISAPI);
    /** Adapters whose vendor payload is JSON (parsed by {@link #parseJsonEvents}), not text lines. */
    public static final Set<String> JSON_PAYLOAD_ADAPTERS = Set.of(HIKVISION_ISAPI);

    /** One punch read from a device: the device's wall clock, never converted. */
    public record DevicePunch(String enrolId, LocalDateTime localTime, String direction, String verifyMethod) {
    }

    /** A line the adapter could not read (1-based line number, error code). */
    public record LineError(int line, String code) {
    }

    public record Parsed(List<DevicePunch> punches, List<LineError> errors) {
    }

    private static final DateTimeFormatter ADMS_TS = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    private static final Map<String, String> ADMS_STATUS = Map.of("0", "IN", "4", "IN", "1", "OUT", "5", "OUT");
    private static final Map<String, String> ADMS_VERIFY = Map.of("1", "FINGERPRINT", "15", "FACE", "4", "CARD",
            "0", "PASSWORD", "3", "PASSWORD");

    /** Parses a text payload of a line-based adapter ({@link #ZKTECO_ADMS} or {@link #FAKE}). */
    public static Parsed parseText(String adapter, String body) {
        List<DevicePunch> out = new ArrayList<>();
        List<LineError> errors = new ArrayList<>();
        String[] lines = body == null ? new String[0] : body.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.isBlank()) {
                continue;
            }
            try {
                out.add(switch (adapter) {
                    case ZKTECO_ADMS -> adms(line);
                    case FAKE -> fake(line);
                    default -> throw new IllegalArgumentException("adapter-not-text");
                });
            } catch (IllegalArgumentException | DateTimeParseException e) {
                errors.add(new LineError(i + 1, e instanceof DateTimeParseException ? "invalid-time"
                        : e.getMessage()));
            }
        }
        return new Parsed(out, errors);
    }

    private static DevicePunch adms(String line) {
        String[] f = line.split("\t", -1);
        if (f.length < 2) {
            throw new IllegalArgumentException("invalid-line");
        }
        String upper = line.toUpperCase(Locale.ROOT);
        if (upper.startsWith("FP ") || upper.startsWith("FACE ") || upper.startsWith("BIODATA")
                || upper.contains("TMP=")) {
            throw new IllegalArgumentException("biometric-data-refused");
        }
        String pin = enrol(f[0]);
        LocalDateTime ts = LocalDateTime.parse(f[1].strip(), ADMS_TS);
        String dir = f.length > 2 ? ADMS_STATUS.getOrDefault(f[2].strip(), "UNKNOWN") : "UNKNOWN";
        String verify = f.length > 3 ? ADMS_VERIFY.getOrDefault(f[3].strip(), "UNKNOWN") : "UNKNOWN";
        return new DevicePunch(pin, ts, dir, verify);
    }

    private static DevicePunch fake(String line) {
        String[] f = line.split(",", -1);
        if (f.length < 2) {
            throw new IllegalArgumentException("invalid-line");
        }
        String dir = f.length > 2 ? PunchParsing.direction(f[2]) : "UNKNOWN";
        if (dir == null) {
            throw new IllegalArgumentException("invalid-direction");
        }
        return new DevicePunch(enrol(f[0]), LocalDateTime.parse(f[1].strip()), dir, "UNKNOWN");
    }

    // ------------------------------------------------------------------------------- Hikvision ISAPI (P2C Dev3)

    /** Keys of an ISAPI event that would carry biometric data or a picture: such an event is refused. */
    private static final Set<String> HIK_BIOMETRIC_KEYS = Set.of("FACEDATA", "FPDATA", "FINGERPRINTDATA",
            "FACETEMPLATE", "FINGERPRINTTEMPLATE", "PICTUREDATA", "FACEPICTUREDATA", "MODELDATA");

    private static final Map<String, String> HIK_STATUS = Map.of("CHECKIN", "IN", "BREAKIN", "IN", "OVERTIMEIN",
            "IN", "CHECKOUT", "OUT", "BREAKOUT", "OUT", "OVERTIMEOUT", "OUT");

    /**
     * Parses an already read JSON tree (maps, lists, scalars) of the {@link #HIKVISION_ISAPI} adapter. The 1-based
     * "line" of an error is the position of the event in the payload.
     */
    public static Parsed parseJsonEvents(String adapter, Object tree) {
        if (!HIKVISION_ISAPI.equals(adapter)) {
            throw new IllegalArgumentException("adapter-not-json");
        }
        List<Map<?, ?>> events = new ArrayList<>();
        collectHikEvents(tree, events);
        List<DevicePunch> out = new ArrayList<>();
        List<LineError> errors = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            try {
                DevicePunch p = hikvision(events.get(i));
                if (p != null) {
                    out.add(p);
                }
            } catch (IllegalArgumentException | DateTimeParseException e) {
                errors.add(new LineError(i + 1, e instanceof DateTimeParseException ? "invalid-time"
                        : e.getMessage()));
            }
        }
        return new Parsed(out, errors);
    }

    /** Flattens the accepted shapes into event maps that carry the person and the time. */
    private static void collectHikEvents(Object node, List<Map<?, ?>> out) {
        if (node instanceof List<?> list) {
            list.forEach(n -> collectHikEvents(n, out));
        } else if (node instanceof Map<?, ?> m) {
            if (m.get("AcsEvent") instanceof Map<?, ?> acs && acs.get("InfoList") instanceof List<?> info) {
                info.forEach(n -> collectHikEvents(n, out));
            } else if (m.get("AccessControllerEvent") instanceof Map<?, ?> ev) {
                java.util.Map<Object, Object> merged = new java.util.LinkedHashMap<>(ev);
                if (!merged.containsKey("time") && m.get("dateTime") != null) {
                    merged.put("time", m.get("dateTime"));
                }
                out.add(merged);
            } else {
                out.add(m);
            }
        }
    }

    private static DevicePunch hikvision(Map<?, ?> ev) {
        for (Object k : ev.keySet()) {
            if (HIK_BIOMETRIC_KEYS.contains(String.valueOf(k).toUpperCase(Locale.ROOT))) {
                throw new IllegalArgumentException("biometric-data-refused");
            }
        }
        Object person = ev.get("employeeNoString") != null ? ev.get("employeeNoString") : ev.get("employeeNo");
        if (person == null || String.valueOf(person).isBlank()) {
            return null; // door / alarm event without a person: not a punch
        }
        Object time = ev.get("time") != null ? ev.get("time") : ev.get("dateTime");
        if (time == null) {
            throw new IllegalArgumentException("invalid-time");
        }
        LocalDateTime local = hikTime(String.valueOf(time).strip());
        String status = PunchParsing.token(ev.get("attendanceStatus") == null ? ""
                : String.valueOf(ev.get("attendanceStatus")));
        String dir = HIK_STATUS.getOrDefault(status, "UNKNOWN");
        return new DevicePunch(enrol(String.valueOf(person)), local, dir,
                hikVerify(ev.get("currentVerifyMode") == null ? null : String.valueOf(ev.get("currentVerifyMode"))));
    }

    /** ISO date-time with or without offset; the device's wall clock is the local part. */
    static LocalDateTime hikTime(String s) {
        try {
            return java.time.OffsetDateTime.parse(s).toLocalDateTime();
        } catch (DateTimeParseException e) {
            return LocalDateTime.parse(s.replace(' ', 'T'));
        }
    }

    /** {@code face}, {@code fp}, {@code card}, {@code cardOrFace}...: one method only when the mode names one. */
    static String hikVerify(String mode) {
        if (mode == null || mode.isBlank()) {
            return "UNKNOWN";
        }
        if (mode.matches(".*[a-z](Or|And)[A-Z].*")) {
            return "UNKNOWN"; // combined mode (cardOrFace, faceAndFp): the method actually used is not known
        }
        String m = mode.toLowerCase(Locale.ROOT);
        if (m.contains("face")) {
            return "FACE";
        }
        if (m.contains("fp") || m.contains("finger")) {
            return "FINGERPRINT";
        }
        if (m.contains("card")) {
            return "CARD";
        }
        if (m.contains("pw") || m.contains("password")) {
            return "PASSWORD";
        }
        return "UNKNOWN";
    }
    // end P2C Dev3

    /** A device user id: 1-64 visible characters. */
    public static String enrol(String raw) {
        String s = raw == null ? "" : raw.strip();
        if (s.isEmpty() || s.length() > 64 || !s.chars().allMatch(c -> c > 32 && c < 127)) {
            throw new IllegalArgumentException("invalid-enrol-id");
        }
        return s;
    }

    /** {@code hex sha256} of a payload: the batch key of a sender that gives none (a re-sent payload is the same). */
    public static String payloadKey(String prefix, byte[] payload) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(prefix.getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
            return "sha256:" + HexFormat.of().formatHex(md.digest(payload)).substring(0, 56);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
