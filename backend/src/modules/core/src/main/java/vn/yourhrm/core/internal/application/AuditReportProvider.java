package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.AuditQueryService.AuditEventView;
import vn.yourhrm.core.internal.application.AuditQueryService.Filter;
import vn.yourhrm.saas.api.ReportDefinition;
import vn.yourhrm.saas.api.ReportDefinition.Column;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.api.ReportDefinition.ParamType;
import vn.yourhrm.saas.api.ReportDefinition.Parameter;
import vn.yourhrm.saas.api.ReportProvider;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The tenant audit log as a report of the SaaS catalogue (US-CORE-094 taken over by BR-SAAS-046, as announced on
 * {@code AuditController}): same columns and masking as the direct audit export, which stays for compatibility. The
 * audit covers the whole tenant, so only a TENANT-scoped {@code core.audit.view} grant may run it.
 */
@Component
class AuditReportProvider implements ReportProvider {

    static final String CODE = "core.audit_log";

    private final AuditQueryService audit;
    private final AuditExports exports;

    AuditReportProvider(AuditQueryService audit, AuditExports exports) {
        this.audit = audit;
        this.exports = exports;
    }

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<ReportDefinition> reports() {
        List<Column> columns = new ArrayList<>();
        for (int i = 0; i < AuditExports.HEADERS_VI.length; i++) {
            columns.add(Column.of("c" + i, AuditExports.HEADERS_VI[i], AuditExports.HEADERS_EN[i], ColumnType.TEXT));
        }
        return List.of(new ReportDefinition(CODE, "core", Kind.REPORT, "Nhật ký kiểm toán", "Audit log",
                "Các sự kiện kiểm toán của tenant trong khoảng thời gian (tối đa 366 ngày)",
                "The tenant's audit events over a period (at most 366 days)", "AUDIT", CorePermissions.AUDIT_VIEW,
                null, null, "OLTP",
                List.of(Parameter.of("from", ParamType.DATE, false, "Từ ngày", "From"),
                        Parameter.of("to", ParamType.DATE, false, "Đến ngày", "To"),
                        Parameter.of("module", ParamType.TEXT, false, "Module", "Module"),
                        Parameter.of("objectType", ParamType.TEXT, false, "Đối tượng", "Entity"),
                        Parameter.of("action", ParamType.TEXT, false, "Hành động", "Action"),
                        Parameter.of("legalEntityId", ParamType.UUID, false, "Pháp nhân", "Legal entity"),
                        Parameter.of("security", ParamType.BOOLEAN, false, "Chỉ sự kiện bảo mật",
                                "Security events only"),
                        // the remaining filters of the audit search screen, so its export matches what is shown
                        Parameter.of("userId", ParamType.UUID, false, "Người thực hiện", "User"),
                        Parameter.of("objectId", ParamType.UUID, false, "Bản ghi", "Record"),
                        new Parameter("channel", ParamType.ENUM, false, "Kênh", "Channel",
                                List.of("UI", "API", "IMPORT", "SYSTEM"), null),
                        Parameter.of("clientIp", ParamType.TEXT, false, "Địa chỉ IP", "Client address"),
                        Parameter.of("correlationId", ParamType.TEXT, false, "Mã tương quan", "Correlation id")),
                columns));
    }

    @Override
    public void run(Query q, RowSink sink) {
        if (!q.scope().tenantWide()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-wide-required", "The audit log needs a TENANT-scoped "
                    + CorePermissions.AUDIT_VIEW + " grant", java.util.Map.of());
        }
        Instant from = q.param("from") instanceof LocalDate d ? d.atStartOfDay(BusinessClock.VIETNAM).toInstant()
                : null;
        Instant to = q.param("to") instanceof LocalDate d ? d.plusDays(1).atStartOfDay(BusinessClock.VIETNAM)
                .toInstant() : null;
        Filter f = new Filter(from, to, (UUID) q.param("userId"), (String) q.param("module"),
                (String) q.param("objectType"), (UUID) q.param("objectId"), (String) q.param("action"),
                (UUID) q.param("legalEntityId"), (String) q.param("channel"), (String) q.param("clientIp"),
                (String) q.param("correlationId"), Boolean.TRUE.equals(q.param("security")));
        for (AuditEventView e : audit.reportRows(f, AuditQueryService.MAX_EXPORT + 1)) {
            sink.row((Object[]) exports.values(e, false));
        }
    }
}
