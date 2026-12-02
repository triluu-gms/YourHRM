package vn.yourhrm.payroll.internal.domain.component;

import java.util.UUID;

/**
 * A payroll run whose configuration snapshot ({@code pay.run_config_snapshot.payload}) contains a component version,
 * with the run's pay period ({@code [periodStart, periodEnd + 1)}). Only protected runs are of interest (see
 * {@link ApprovedRunGuard#PROTECTED_RUN_STATUSES}).
 */
public record RunUsage(UUID runId, String runNo, String status, EffectivePeriod period) {
}
