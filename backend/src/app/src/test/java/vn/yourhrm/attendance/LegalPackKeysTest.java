package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.leave.SiSickLeaveTracker;

/**
 * P2C Dev3 (BR-ATT-018 / 064): every legal parameter key T&amp;A reads is defined, with a value, in the initial VN
 * legal pack seed ({@code legal-packs/vn-initial-2026.json}, [verify-legal]) and in the dev stand-in, so a tenant on
 * the initial pack gets no {@code legal-parameter-missing} for roster checks or SI sick-leave tracking.
 */
class LegalPackKeysTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static Set<String> attendanceKeys() throws IllegalAccessException {
        Set<String> keys = new TreeSet<>();
        for (Field f : AttendanceLegalParameters.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                f.setAccessible(true);
                String v = (String) f.get(null);
                if (v != null && (v.startsWith("LABOUR.") || v.startsWith("LEAVE."))) {
                    keys.add(v);
                }
            }
        }
        keys.add(SiSickLeaveTracker.PARAM);
        return keys;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> read(String resource) throws Exception {
        try (InputStream in = LegalPackKeysTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return JSON.readValue(in, Map.class);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theInitialPackDefinesAndValuesEveryAttendanceKey() throws Exception {
        Map<String, Object> pack = read("legal-packs/vn-initial-2026.json");
        Set<String> defined = ((List<Map<String, Object>>) pack.get("definitions")).stream()
                .map(d -> (String) d.get("key")).collect(Collectors.toSet());
        Map<String, Object> values = new HashMap<>();
        ((List<Map<String, Object>>) pack.get("values")).forEach(v -> values.put((String) v.get("key"), v));
        List<String> missing = new ArrayList<>();
        for (String k : attendanceKeys()) {
            if (!defined.contains(k) || !values.containsKey(k)) {
                missing.add(k);
            }
            if (values.get(k) instanceof Map<?, ?> v) {
                assertThat(String.valueOf(v.get("legalRef"))).as(k).contains("[verify-legal]");
            }
        }
        assertThat(missing).as("keys read by T&A but missing in the initial pack").isEmpty();

        Map<String, Object> sick = (Map<String, Object>) ((Map<String, Object>) values
                .get(SiSickLeaveTracker.PARAM)).get("value");
        assertThat((List<Map<String, Object>>) sick.get("normal")).extracting(t -> t.get("days"))
                .containsExactly(30, 40, 60);
        assertThat((List<Map<String, Object>>) sick.get("hazardous")).extracting(t -> t.get("days"))
                .containsExactly(40, 50, 70);
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDevStandInHasEveryAttendanceKey() throws Exception {
        Map<String, Object> values = (Map<String, Object>) read("dev/legal-parameters.json").get("values");
        assertThat(attendanceKeys()).allMatch(values::containsKey);
    }
}
