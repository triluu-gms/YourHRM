package vn.yourhrm.core.internal.application;

import java.util.HashMap;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.AuditLog.SecurityEventType;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Core's side of the SaaS reporting framework's audit (BR-SAAS-046 / 053, US-SAAS-047 / 052; BR-CORE-091): an export
 * or download of personal data becomes the security event {@code PERSONAL_DATA_EXPORTED} /
 * {@code PERSONAL_DATA_DOWNLOADED} filed under the data's owner module, with the report or file, its parameters and
 * the row count; other actions (an "uploaded" mark) are business actions. Written in the tenant audit chain in its
 * own Core transaction, by the current actor.
 */
@Component
class CoreExportAuditTrail implements ExportAuditTrail {

    private static final int MAX_DETAIL = 1000;

    private final AuditWriter writer;

    CoreExportAuditTrail(AuditWriter writer) {
        this.writer = writer;
    }

    @Override
    @Transactional
    public void record(Entry e) {
        if (!AuditLogService.MODULES.contains(e.module())) {
            throw ApiException.unprocessable("invalid-audit-module", "Unknown module " + e.module());
        }
        Map<String, String> details = new HashMap<>();
        e.details().forEach((k, v) -> details.put(k, v != null && v.length() > MAX_DETAIL
                ? v.substring(0, MAX_DETAIL) : v));
        details.put("via", "saas.reporting");
        String action;
        if (e.personalData() && ("EXPORT".equals(e.action()) || "DOWNLOAD".equals(e.action()))) {
            details.put("businessAction", e.action());
            action = ("EXPORT".equals(e.action()) ? SecurityEventType.PERSONAL_DATA_EXPORTED
                    : SecurityEventType.PERSONAL_DATA_DOWNLOADED).name();
        } else {
            action = e.action();
        }
        writer.append(AuditWriter.Event.ofCurrentActor(action, e.module(), e.objectType(), e.objectId(),
                e.legalEntityId(), details, false));
    }
}
