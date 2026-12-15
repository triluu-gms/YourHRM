package vn.yourhrm.saas.internal.domain.integration;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

/**
 * The public webhook events (BR-SAAS-058) and how internal outbox events map onto them (D-dev4-07). The payload is
 * thin (D-dev4-05): the public type, the ids of the record and its legal entity, and the public API path to read it,
 * never a name, an amount or any other personal data. {@code applicant.hired} waits for the Recruitment module.
 */
public final class WebhookEvents {

    /** A public event type with its labels and the API client scope that reads its record. */
    public record EventType(String code, String labelVi, String labelEn, String readScope) {
    }

    /**
     * A mapped event: the public type, the legal entity (for the subscription's filter) and the data object.
     *
     * @param data ids and codes only
     */
    public record PublicEvent(String type, UUID legalEntityId, Map<String, Object> data) {
    }

    /** What a mapping reads from the source payload. */
    public interface Source {

        String text(String field);

        UUID uuid(String field);
    }

    public static final String TEST = "webhook.test";

    /**
     * Public types reserved but not supported yet (D-dev4-13): {@code applicant.hired} comes with the Recruitment
     * module's public api and {@code rec.CandidateHired} (thin payload, D7). Listed in the OpenAPI document.
     */
    public static final List<String> NOT_YET_SUPPORTED = List.of("applicant.hired");

    private static final Map<String, EventType> TYPES = new LinkedHashMap<>();
    private static final Map<String, Function<Source, Optional<PublicEvent>>> MAPPINGS = new LinkedHashMap<>();

    static {
        type("employee.created", "Nhân viên được tuyển mới", "Employee hired", "employees:read");
        type("employee.updated", "Thông tin việc làm/phân công thay đổi", "Employment or assignment changed",
                "employees:read");
        type("employee.terminated", "Nhân viên nghỉ việc", "Employee terminated", "employees:read");
        type("contract.signed", "Hợp đồng lao động được ký", "Labour contract signed", "contracts:read");
        type("leave.approved", "Đơn nghỉ được duyệt", "Leave approved", "leave:read");
        type("attendance.closed", "Bảng công được chốt", "Attendance period closed", "attendance:read");
        type("payroll.approved", "Bảng lương được duyệt", "Payroll approved", "payroll:read");
        type("payroll.paid", "Bảng lương đã chi trả", "Payroll paid", "payroll:read");
        type(TEST, "Sự kiện thử", "Test event", null);

        MAPPINGS.put("people.EmployeeHired", s -> employee("employee.created", s));
        MAPPINGS.put("people.EmploymentChanged", s -> employee("employee.updated", s));
        MAPPINGS.put("people.AssignmentChanged", s -> employee("employee.updated", s));
        MAPPINGS.put("people.EmployeeTerminated", s -> employee("employee.terminated", s));
        MAPPINGS.put("people.ContractChanged", s -> {
            String subtype = s.text("subtype");
            if (!Set.of("SIGNED", "RENEWED", "CONVERTED").contains(subtype)) {
                return Optional.empty();
            }
            UUID contract = s.uuid("contractId");
            return Optional.of(new PublicEvent("contract.signed", s.uuid("legalEntityId"), data(
                    "contractId", contract, "employmentId", s.uuid("employmentId"), "legalEntityId",
                    s.uuid("legalEntityId"), "subtype", subtype, "resource", path("contracts", contract))));
        });
        MAPPINGS.put("att.AbsenceChanged", s -> {
            if (!"APPROVED".equals(s.text("status"))) {
                return Optional.empty();
            }
            UUID request = s.uuid("leaveRequestId");
            return Optional.of(new PublicEvent("leave.approved", s.uuid("legalEntityId"), data(
                    "leaveRequestId", request, "employmentId", s.uuid("employmentId"), "legalEntityId",
                    s.uuid("legalEntityId"), "resource", path("leave-requests", request))));
        });
        MAPPINGS.put("att.AttendancePeriodClosed", s -> Optional.of(new PublicEvent("attendance.closed",
                s.uuid("legalEntityId"), data("periodId", s.uuid("periodId"), "legalEntityId", s.uuid("legalEntityId"),
                        "periodStart", s.text("periodStart"), "periodEnd", s.text("periodEnd"), "resultVersion",
                        s.text("resultVersion"), "resource", "/daily-timesheets"))));
        MAPPINGS.put("pay.PayrollRunStatusChanged", s -> {
            String type = switch (String.valueOf(s.text("status"))) {
                case "APPROVED" -> "payroll.approved";
                case "PAID" -> "payroll.paid";
                default -> null;
            };
            if (type == null) {
                return Optional.empty();
            }
            UUID run = s.uuid("runId");
            return Optional.of(new PublicEvent(type, s.uuid("legalEntityId"), data("runId", run, "runNo",
                    s.text("runNo"), "legalEntityId", s.uuid("legalEntityId"), "periodMonth", s.text("periodMonth"),
                    "runType", s.text("runType"), "resource", "/payroll-results?runId=" + run)));
        });
    }

    private WebhookEvents() {
    }

    private static void type(String code, String vi, String en, String scope) {
        TYPES.put(code, new EventType(code, vi, en, scope));
    }

    private static Optional<PublicEvent> employee(String type, Source s) {
        UUID employment = s.uuid("employmentId");
        if (employment == null) {
            return Optional.empty();
        }
        return Optional.of(new PublicEvent(type, s.uuid("legalEntityId"), data("employmentId", employment,
                "personId", s.uuid("personId"), "legalEntityId", s.uuid("legalEntityId"), "effectiveDate",
                s.text("effectiveDate"), "resource", path("employees", employment))));
    }

    private static String path(String resource, UUID id) {
        return id == null ? "/" + resource : "/" + resource + "/" + id;
    }

    private static Map<String, Object> data(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put((String) kv[i], kv[i + 1] instanceof UUID u ? u.toString() : kv[i + 1]);
            }
        }
        return m;
    }

    /** The subscribable types (the test event excluded). */
    public static List<EventType> subscribable() {
        return TYPES.values().stream().filter(t -> !TEST.equals(t.code())).toList();
    }

    public static Optional<EventType> type(String code) {
        return Optional.ofNullable(TYPES.get(code));
    }

    /** The unknown or not subscribable codes among {@code codes}, sorted. */
    public static Set<String> unknown(Collection<String> codes) {
        Set<String> out = new TreeSet<>();
        for (String c : codes) {
            if (!TYPES.containsKey(c) || TEST.equals(c)) {
                out.add(c);
            }
        }
        return out;
    }

    /** Internal event types the webhook consumer subscribes to. */
    public static Set<String> sourceTypes() {
        return new LinkedHashSet<>(MAPPINGS.keySet());
    }

    /** The public event of an internal one, empty when it is not published (e.g. a run that became CALCULATED). */
    public static Optional<PublicEvent> map(String sourceType, Source source) {
        Function<Source, Optional<PublicEvent>> f = MAPPINGS.get(sourceType);
        return f == null ? Optional.empty() : f.apply(source);
    }
}
