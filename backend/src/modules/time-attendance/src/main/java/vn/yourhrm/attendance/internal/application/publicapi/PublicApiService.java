package vn.yourhrm.attendance.internal.application.publicapi;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Batch;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Item;
import vn.yourhrm.attendance.internal.application.capture.PunchIntakeService.Receipt;
import vn.yourhrm.attendance.internal.application.leave.LeaveBalanceService;
import vn.yourhrm.attendance.internal.application.timesheet.TimesheetQueries;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty;
import vn.yourhrm.attendance.internal.infra.timesheet.TimesheetStore.DayRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Public API of T&amp;A (BR-ATT-085): external systems push punches and read daily timesheets and leave balances, in a
 * stable contract (v1 records below, independent of the internal views). Authorisation is the caller's permissions
 * and data scope like any other caller ({@code att.device.ingest}, {@code att.timesheet.view},
 * {@code att.leave_balance.view}).
 *
 * <p>// TA-INTEGRATE: SaaS API clients (BR-SAAS-055/056, not built): the caller is a technical user account today; when
 * SaaS issues client-credentials tokens with tenant-scoped API credentials, bind them to a Core role with these
 * permissions and move the rate limit below to the SaaS gateway (ATT-C-04).
 *
 * <p>Rate limit (ATT-C-04, X-05 50 punches/s per tenant): a token bucket per tenant on the pushed punches
 * ({@code yhrm.attendance.public-api.punches-per-second}, burst = 10 s worth) and on the read calls
 * ({@code reads-per-second}); above it, 429 {@code rate-limited}. In memory per instance.
 */
@Service
public class PublicApiService {

    /** A pushed punch: by employment (the external system knows it) or by terminal + enrol id (mapping). */
    public record PunchV1(UUID employmentId, String terminalCode, String enrolId, LocalDateTime time,
            String direction) {
    }

    public record DayV1(UUID employmentId, LocalDate workDate, String dayType, String dayStatus, String primaryCode,
            List<CodeV1> codes, Instant firstInAt, Instant lastOutAt, BigDecimal scheduledHours,
            BigDecimal workedHours, int lateMinutes, int earlyMinutes, BigDecimal nightHours, List<String> exceptions,
            int calcVersion, Instant calcAt) {
    }

    public record CodeV1(String code, BigDecimal quantity, BigDecimal hours) {
    }

    public record BalanceV1(String leaveTypeCode, int leaveYear, LocalDate yearStart, LocalDate yearEnd,
            BigDecimal balance, BigDecimal pending, BigDecimal available) {
    }

    private final PunchIntakeService intake;
    private final TimesheetQueries timesheets;
    private final LeaveBalanceService balances;
    private final double punchRate;
    private final double readRate;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public PublicApiService(PunchIntakeService intake, TimesheetQueries timesheets, LeaveBalanceService balances,
            @Value("${yhrm.attendance.public-api.punches-per-second:50}") double punchRate,
            @Value("${yhrm.attendance.public-api.reads-per-second:20}") double readRate) {
        this.intake = intake;
        this.timesheets = timesheets;
        this.balances = balances;
        this.punchRate = punchRate;
        this.readRate = readRate;
    }

    public Receipt pushPunches(String batchId, List<PunchV1> punches) {
        List<PunchV1> list = punches == null ? List.of() : punches;
        take("push", Math.max(1, list.size()), punchRate);
        String key = batchId == null || batchId.isBlank() ? null : batchId.strip();
        if (key == null) {
            StringBuilder b = new StringBuilder();
            list.forEach(p -> b.append(p).append('\n'));
            key = DevicePayloads.payloadKey("api", b.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        List<Item> items = list.stream().map(p -> new Item(p.terminalCode(), p.enrolId(), p.employmentId(), p.time(),
                p.direction(), null)).toList();
        return intake.ingest(new Batch(PunchIntakeService.SOURCE_API, null, key, DevicePayloads.GENERIC_JSON,
                clientRef(), null, items, List.of()));
    }

    public List<DayV1> timesheet(UUID employmentId, LocalDate from, LocalDate to) {
        take("read", 1, readRate);
        return timesheets.ofEmployment(employmentId, from, to).stream().map(PublicApiService::day).toList();
    }

    public List<BalanceV1> leaveBalances(UUID employmentId, LocalDate asOf) {
        take("read", 1, readRate);
        return balances.balances(employmentId, asOf).stream().map(b -> new BalanceV1(b.leaveTypeCode(),
                b.leaveYear(), b.yearStart(), b.yearEnd(), b.balance(), b.pending(), b.available())).toList();
    }

    private static DayV1 day(DayRow d) {
        return new DayV1(d.employmentId(), d.workDate(), d.dayType(), d.dayStatus(), d.primaryCode(),
                d.codes() == null ? List.of() : d.codes().stream().map(PublicApiService::code).toList(),
                d.firstInAt(), d.lastOutAt(), d.scheduledHours(), d.workedHours(), d.lateMin(), d.earlyMin(),
                d.nightHours(), d.exceptions(), d.calcVersion(), d.calcAt());
    }

    private static CodeV1 code(CodeQty c) {
        return new CodeV1(c.code(), c.qty(), c.hours());
    }

    private static String clientRef() {
        UUID user = TenantContext.current().userAccountId();
        return user == null ? null : "user:" + user;
    }

    // ------------------------------------------------------------------------------------------- rate limit

    private void take(String kind, int units, double ratePerSecond) {
        if (ratePerSecond <= 0) {
            return;
        }
        String key = TenantContext.current().tenantId() + "|" + kind;
        Bucket b = buckets.computeIfAbsent(key, k -> new Bucket(ratePerSecond * 10));
        if (!b.take(units, ratePerSecond)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate-limited",
                    "Too many requests for this tenant; retry later (at most " + (long) ratePerSecond + "/s)");
        }
    }

    /** Token bucket refilled continuously. */
    static final class Bucket {
        private final double capacity;
        private double tokens;
        private long last = System.nanoTime();

        Bucket(double capacity) {
            this.capacity = capacity;
            this.tokens = capacity;
        }

        synchronized boolean take(int units, double rate) {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - last) / 1e9 * rate);
            last = now;
            if (units > capacity) {
                return false;
            }
            if (tokens < units) {
                return false;
            }
            tokens -= units;
            return true;
        }
    }

    /** Test hook: forget the buckets. */
    public void resetLimits() {
        buckets.clear();
    }
}
