package vn.yourhrm.payroll.internal.application.run;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.run.RunAuditStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;

/**
 * The per-run audit screen (US-PAY-111, BR-PAY-121; decision P16-05). Payroll writes its history to Core's audit store
 * (row audit on configuration, inputs, run lifecycle, unlocks, files and journals; business actions GENERATE /
 * DOWNLOAD / EXPORT / ARCHIVE against {@code payroll_run}) but cannot read it: Core owns the audit read model. This
 * lists the audited objects of the run so the screen asks Core's audit search
 * ({@code GET /api/v1/core/audit/events?module=pay&objectType=..&objectId=..}) for each, merged by time.
 */
@Service
public class RunAuditService {

    /** Module filter of Core's audit search for every payroll object (object schema). */
    public static final String MODULE = "pay";

    public record AuditObject(String module, String objectType, UUID objectId, String label, String status,
            Instant createdAt) {
    }

    public record RunAuditView(UUID runId, String runNo, List<AuditObject> objects) {
    }

    private final RunAccess access;
    private final RunAuditStore store;

    RunAuditService(RunAccess access, RunAuditStore store) {
        this.access = access;
        this.store = store;
    }

    @PayTransactional(readOnly = true)
    public RunAuditView objects(UUID runId) {
        RunRow run = access.visible(runId, PayrollPermissions.RUN_VIEW, false);
        return new RunAuditView(run.id(), run.runNo(), store.objects(run.id(), run.payPeriodId()).stream()
                .map(o -> new AuditObject(MODULE, o.objectType(), o.objectId(), o.label(), o.status(), o.createdAt()))
                .toList());
    }
}
