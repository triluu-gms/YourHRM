package vn.yourhrm.saas.internal.application.support;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.AccessFilter;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.AccessRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The operator access log (BR-SAAS-037, US-SAAS-019, R3-08 minimal): who accessed the tenant, when, why (ticket,
 * reason), under which grant and scope, and what was viewed, changed or exported. Tenant admins filter and export it
 * (Excel); the security officer sees it across tenants in the back-office (US-SAAS-020). Break-glass (BR-SAAS-036) is
 * a manual two-person procedure in Phase 1: the back-office only records it, here, in the platform chain and in each
 * affected tenant's audit store.
 */
@Service
public class OperatorAccessLogService {

    static final int MAX_ROWS = 10_000;
    /** BR-SAAS-036: a break-glass access lasts at most 4 hours. [verify-legal] not a legal value; vendor policy. */
    static final long BREAK_GLASS_MAX_SECONDS = 4 * 3600L;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    /** One row as shown to the tenant. */
    public record Entry(UUID id, Instant occurredAt, UUID operatorId, String operatorName, String accessType,
            UUID supportGrantId, String ticketRef, String reason, String action, List<String> modules,
            String objectType, UUID auditEventId, Map<String, Object> detail, String clientIp, UUID tenantId) {
    }

    /** A break-glass access recorded after the fact (two vendor people, an incident, the affected tenants). */
    public record BreakGlass(List<UUID> tenantIds, String incidentRef, String reason, UUID secondApproverId,
            String secondApproverName, Instant startedAt, Instant endedAt, String actionsTaken) {
    }

    private final SupportGrantStore store;
    private final PlatformAudit platformAudit;
    private final ObjectProvider<TenantAuditTrail> tenantAudit;
    private final JsonMapper json;
    private final BusinessClock clock;
    private final TransactionTemplate platformTx;

    public OperatorAccessLogService(SupportGrantStore store, PlatformAudit platformAudit,
            ObjectProvider<TenantAuditTrail> tenantAudit, JsonMapper json,
            BusinessClock clock, @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTxManager) {
        this.store = store;
        this.platformAudit = platformAudit;
        this.tenantAudit = tenantAudit;
        this.json = json;
        this.clock = clock;
        this.platformTx = new TransactionTemplate(platformTxManager);
    }

    // ------------------------------------------------------------------------------------------------- tenant side

    @SaasTransactional(readOnly = true)
    public List<Entry> ofTenant(Instant from, Instant to, UUID operatorId, UUID supportGrantId, String action,
            Integer limit) {
        SupportGrantService.refuseSupportSession();
        return store.accessLog(new AccessFilter(from, to, operatorId, supportGrantId, action,
                TenantContext.current().tenantId(), clamp(limit))).stream().map(this::entry).toList();
    }

    /** The filtered log as an Excel file (vi or en headers). */
    @SaasTransactional(readOnly = true)
    public byte[] exportXlsx(Instant from, Instant to, UUID operatorId, UUID supportGrantId, String action,
            boolean english) {
        SupportGrantService.refuseSupportSession();
        List<AccessRow> rows = store.accessLog(new AccessFilter(from, to, operatorId, supportGrantId, action,
                TenantContext.current().tenantId(), MAX_ROWS));
        return xlsx(rows, english);
    }

    // ----------------------------------------------------------------------------------------------- platform side

    /** Operator access across tenants for the security officer (US-SAAS-020). */
    public List<Entry> report(UUID tenantId, UUID operatorId, Instant from, Instant to, String action,
            Integer limit) {
        return platformTx.execute(s -> store.accessReport(new AccessFilter(from, to, operatorId, null, action,
                tenantId, clamp(limit)))).stream().map(this::entry).toList();
    }

    /**
     * Records a break-glass access (BR-SAAS-036, manual in P1): the recording operator and a second, different
     * approver, an incident reference, at most 4 hours. One SESSION_START and one SESSION_END row per affected tenant
     * (no grant), an event in each tenant's audit store and one in the platform chain.
     */
    public List<Entry> recordBreakGlass(BreakGlass b, String operatorName) {
        UUID operator = PlatformContext.operatorId();
        if (operator == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        if (b == null || b.tenantIds() == null || b.tenantIds().isEmpty()) {
            throw ApiException.unprocessable("tenants-required", "Name the affected tenants");
        }
        if (b.incidentRef() == null || b.incidentRef().isBlank() || b.reason() == null || b.reason().isBlank()) {
            throw ApiException.unprocessable("incident-required", "Break-glass needs an incident reference and a reason");
        }
        if (b.secondApproverId() == null || b.secondApproverId().equals(operator)) {
            throw ApiException.unprocessable("second-approver-required",
                    "Break-glass needs a second vendor approver other than the recording operator");
        }
        Instant start = b.startedAt() == null ? clock.now() : b.startedAt();
        Instant end = b.endedAt() == null ? start : b.endedAt();
        if (end.isBefore(start) || end.getEpochSecond() - start.getEpochSecond() > BREAK_GLASS_MAX_SECONDS) {
            throw ApiException.unprocessable("invalid-window", "A break-glass access lasts at most 4 hours");
        }
        String name = operatorName == null || operatorName.isBlank() ? operator.toString() : operatorName.strip();
        String reason = b.reason().strip();
        List<UUID> ids = platformTx.execute(s -> {
            ArrayList<UUID> out = new ArrayList<>();
            for (UUID tenant : b.tenantIds()) {
                UUID audit = tenantAudit.getIfAvailable() == null ? null : tenantAudit.getObject().append(tenant,
                        operator, null, "BREAK_GLASS_ACCESS", "operator_access_log", null, Map.of(
                                "incidentRef", b.incidentRef().strip(), "reason", reason,
                                "secondApprover", String.valueOf(b.secondApproverId()),
                                "startedAt", start.toString(), "endedAt", end.toString()));
                String detail = json.writeValueAsString(Map.of("incidentRef", b.incidentRef().strip(),
                        "secondApproverId", b.secondApproverId().toString(),
                        "secondApproverName", b.secondApproverName() == null ? "" : b.secondApproverName(),
                        "actionsTaken", b.actionsTaken() == null ? "" : b.actionsTaken()));
                UUID session = Ids.newId();
                out.add(store.insertAccessAsPlatform(new NewAccess(tenant, operator, name, "BREAK_GLASS", null,
                        session, b.incidentRef().strip(), reason, "SESSION_START", Set.of(), null, audit,
                        detail, null, start)));
                out.add(store.insertAccessAsPlatform(new NewAccess(tenant, operator, name, "BREAK_GLASS", null,
                        session, b.incidentRef().strip(), reason, "SESSION_END", Set.of(), null, audit,
                        detail, null, end)));
            }
            platformAudit.record("support.BreakGlassRecorded", null, Map.of("incident_ref", b.incidentRef().strip(),
                    "tenants", b.tenantIds().stream().map(UUID::toString).toList(),
                    "second_approver_id", b.secondApproverId().toString(), "started_at", start.toString(),
                    "ended_at", end.toString()));
            return out;
        });
        return platformTx.execute(s -> store.accessReport(new AccessFilter(null, null, operator, null, null, null,
                MAX_ROWS))).stream().filter(r -> ids.contains(r.id())).map(this::entry).toList();
    }

    // --------------------------------------------------------------------------------------------------- helpers

    private static int clamp(Integer limit) {
        return limit == null ? 500 : Math.max(1, Math.min(limit, MAX_ROWS));
    }

    @SuppressWarnings("unchecked")
    private Entry entry(AccessRow r) {
        Map<String, Object> detail = r.detail() == null ? Map.of() : json.readValue(r.detail(), Map.class);
        return new Entry(r.id(), r.occurredAt(), r.operatorId(), r.operatorDisplay(), r.accessType(),
                r.supportGrantId(), r.ticketRef(), r.reason(), r.action(), r.modules(), r.objectType(),
                r.auditEventId(), detail, r.clientIp(), r.tenantId());
    }

    private static final String[] HEADERS_VI = {"Thời điểm (giờ VN)", "Nhà vận hành", "ID nhà vận hành", "Loại truy cập",
        "Quyền hỗ trợ", "Ticket", "Lý do", "Hành động", "Module", "Chi tiết", "Địa chỉ IP"};
    private static final String[] HEADERS_EN = {"Time (Vietnam)", "Operator", "Operator ID", "Access type",
        "Support grant", "Ticket", "Reason", "Action", "Modules", "Detail", "Client IP"};

    static byte[] xlsx(List<AccessRow> rows, boolean english) {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(500); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle header = wb.createCellStyle();
            Font bold = wb.createFont();
            bold.setBold(true);
            header.setFont(bold);
            Sheet sheet = wb.createSheet(english ? "Operator access" : "Truy cap nha van hanh");
            String[] headers = english ? HEADERS_EN : HEADERS_VI;
            Row h = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                h.createCell(i).setCellValue(headers[i]);
                h.getCell(i).setCellStyle(header);
            }
            int n = 1;
            for (AccessRow r : rows) {
                Row row = sheet.createRow(n++);
                String[] v = {
                    LocalDateTime.ofInstant(r.occurredAt(), BusinessClock.VIETNAM).format(TIME),
                    r.operatorDisplay(), String.valueOf(r.operatorId()), r.accessType(),
                    r.supportGrantId() == null ? "" : r.supportGrantId().toString(), r.ticketRef(), r.reason(),
                    r.action(), String.join(", ", r.modules()), r.detail(), r.clientIp()};
                for (int i = 0; i < v.length; i++) {
                    row.createCell(i).setCellValue(safe(v[i]));
                }
            }
            wb.write(out);
            wb.dispose();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** No formulas from data: a leading = + - @ is escaped with an apostrophe. */
    static String safe(String s) {
        if (s == null) {
            return "";
        }
        return !s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 ? "'" + s : s;
    }
}
