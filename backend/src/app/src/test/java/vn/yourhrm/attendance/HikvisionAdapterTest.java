package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.DevicePunch;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.LineError;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.Parsed;

/** P2C Dev3 (BR-ATT-021): the Hikvision ISAPI adapter of the online connector, pure parsing. */
class HikvisionAdapterTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    static Parsed parse(String json) {
        return DevicePayloads.parseJsonEvents(DevicePayloads.HIKVISION_ISAPI, JSON.readValue(json, Object.class));
    }

    @Test
    void theEventSearchAnswerGivesOnePunchPerPersonEvent() {
        Parsed p = parse("""
                {"AcsEvent":{"searchID":"1","totalMatches":3,"InfoList":[
                  {"major":5,"minor":75,"time":"2027-01-05T07:58:03+07:00","employeeNoString":"101",
                   "attendanceStatus":"checkIn","currentVerifyMode":"face","serialNo":11},
                  {"major":5,"minor":75,"time":"2027-01-05T17:31:00+07:00","employeeNoString":"101",
                   "attendanceStatus":"checkOut","currentVerifyMode":"cardOrFace","serialNo":12},
                  {"major":3,"minor":1024,"time":"2027-01-05T18:00:00+07:00","serialNo":13}
                ]}}""");
        assertThat(p.errors()).isEmpty();
        assertThat(p.punches()).containsExactly(
                new DevicePunch("101", LocalDateTime.of(2027, 1, 5, 7, 58, 3), "IN", "FACE"),
                new DevicePunch("101", LocalDateTime.of(2027, 1, 5, 17, 31, 0), "OUT", "UNKNOWN"));
    }

    @Test
    void pushedEventNotificationsAloneOrInAnArrayAreRead() {
        Parsed one = parse("""
                {"ipAddress":"10.0.0.5","dateTime":"2027-01-05T08:00:00+07:00","eventType":"AccessControllerEvent",
                 "AccessControllerEvent":{"majorEventType":5,"subEventType":75,"employeeNoString":"A7",
                 "attendanceStatus":"breakOut","currentVerifyMode":"fp"}}""");
        assertThat(one.punches()).containsExactly(
                new DevicePunch("A7", LocalDateTime.of(2027, 1, 5, 8, 0), "OUT", "FINGERPRINT"));

        Parsed many = parse("""
                [{"dateTime":"2027-01-05 08:00:00","AccessControllerEvent":{"employeeNo":9,"attendanceStatus":"x"}},
                 {"dateTime":"2027-01-05T08:01:00","AccessControllerEvent":{"employeeNoString":"10",
                  "currentVerifyMode":"card"}}]""");
        assertThat(many.punches()).extracting(DevicePunch::enrolId, DevicePunch::direction, DevicePunch::verifyMethod)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("9", "UNKNOWN", "UNKNOWN"),
                        org.assertj.core.groups.Tuple.tuple("10", "UNKNOWN", "CARD"));
    }

    @Test
    void biometricDataAndBadTimesAreRefusedPerEvent() {
        Parsed p = parse("""
                {"AcsEvent":{"InfoList":[
                  {"time":"2027-01-05T07:58:03+07:00","employeeNoString":"1","faceData":"AAAA"},
                  {"time":"yesterday","employeeNoString":"2"},
                  {"employeeNoString":"3"},
                  {"time":"2027-01-05T07:59:00+07:00","employeeNoString":"4","currentVerifyMode":"password"}
                ]}}""");
        assertThat(p.errors()).containsExactly(new LineError(1, "biometric-data-refused"),
                new LineError(2, "invalid-time"), new LineError(3, "invalid-time"));
        assertThat(p.punches()).extracting(DevicePunch::enrolId, DevicePunch::verifyMethod)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("4", "PASSWORD"));
    }

    @Test
    void theAdapterIsAnAcceptedConnectorAdapter() {
        assertThat(DevicePayloads.ADAPTERS).contains(DevicePayloads.HIKVISION_ISAPI);
        assertThat(DevicePayloads.JSON_PAYLOAD_ADAPTERS).containsExactly(DevicePayloads.HIKVISION_ISAPI);
        assertThat(List.of(DevicePayloads.ZKTECO_ADMS, DevicePayloads.FAKE))
                .noneMatch(DevicePayloads.JSON_PAYLOAD_ADAPTERS::contains);
    }
}
