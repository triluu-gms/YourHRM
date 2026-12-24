package vn.yourhrm.payroll.internal.application.retro;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore.Case;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore.Detection;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore.Origin;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Automatic retro detection (US-PAY-085, decision P14-02): a change that reaches back into a period an approved
 * REGULAR / FINAL_SETTLEMENT run already paid becomes a retro work item per employment x origin period
 * ({@code pay.retro_case}). Sources:
 * <ul>
 *   <li>People salary / allowance versions and dependant registrations recorded after the origin run's People
 *       watermark (scanned: {@link #detect}, and before every REGULAR / FINAL_SETTLEMENT calculation);</li>
 *   <li>{@code people.PrimaryEmploymentChanged} from a past month (both the new and the previous primary);</li>
 *   <li>{@code att.RetroDeltaCreated} (IF-PAY-C-25): T&amp;A retro delta lines of a locked period;</li>
 *   <li>a legal parameter pack with a past effective date ({@code PayrollLegalPackJobs}, P13-07).</li>
 * </ul>
 * The deltas themselves are computed by the next open run that includes the case (US-PAY-086).
 */
@Service
public class RetroService {

    /** A case as shown. */
    public record CaseView(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, UUID originRunId,
            UUID originPayPeriodId, LocalDate originPeriodMonth, List<String> causes,
            List<Map<String, Object>> causeRefs, String status, UUID targetRunId, Instant detectedAt,
            Instant resolvedAt, String note, int version) {
    }

    public record DetectResult(int detected, List<CaseView> cases) {
    }

    /** One component delta of the retro report. */
    public record ItemView(UUID id, UUID caseId, UUID employmentId, UUID legalEntityId, LocalDate originMonth,
            UUID originRunId, String componentCode, java.math.BigDecimal original, java.math.BigDecimal recalculated,
            java.math.BigDecimal delta, java.math.BigDecimal taxableDelta, String cause, UUID targetRunId,
            String status) {
    }

    private final RetroStore store;
    private final AuthorizationService authz;
    private final JsonMapper json;
    private final PayAccess access;

    private final EntitlementCheck entitlement;

    RetroService(RetroStore store, AuthorizationService authz, JsonMapper json, PayAccess access,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.store = store;
        this.authz = authz;
        this.json = json;
        this.access = access;
    }

    /** Scans People's changes of the legal entity (all the user may update when null) against the approved runs. */
    @PayTransactional
    public DetectResult detect(UUID legalEntityId) {
        if (legalEntityId != null && !authz.can(PayrollPermissions.RUN_UPDATE,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        Set<UUID> touched = new LinkedHashSet<>();
        for (Detection d : scan(legalEntityId, null)) {
            if (authz.can(PayrollPermissions.RUN_UPDATE, new AuthorizationTarget.LegalEntity(
                    d.origin().legalEntityId()))) {
                record(d).ifPresent(touched::add);
            }
        }
        List<Case> found = new ArrayList<>();
        for (UUID id : touched) {
            store.get(id, false).ifPresent(found::add);
        }
        // confidential employees' cases are recorded but not shown (BR-PAY-120, P19-01)
        return new DetectResult(touched.size(), access.visible(found, Case::employmentId, RetroService::window)
                .stream().map(this::view).toList());
    }

    /** The scan without permission checks (a run being calculated detects for its own legal entity). */
    public int detectSystem(UUID legalEntityId, UUID employmentId) {
        int n = 0;
        for (Detection d : scan(legalEntityId, employmentId)) {
            if (record(d).isPresent()) {
                n++;
            }
        }
        return n;
    }

    /**
     * Records the detection unless payroll is no longer entitled for the origin run's legal entity (BR-SAAS-008): an
     * ended or never bought module gets no new retro work, whatever event or scan found it.
     */
    private Optional<UUID> record(Detection d) {
        return entitlement.isEnabled("module.pay", d.origin().legalEntityId()) ? store.record(d) : Optional.empty();
    }

    private List<Detection> scan(UUID le, UUID employment) {
        List<Detection> out = new ArrayList<>(store.salaryChanges(le, employment));
        out.addAll(store.dependantChanges(le, employment));
        return out;
    }

    /** PIT-primary employment changed from {@code validFrom}: the family deduction of those tax months changes. */
    public boolean primaryEmploymentChanged(List<UUID> employments, LocalDate validFrom, LocalDate validTo,
            String ref) {
        boolean any = false;
        for (UUID e : employments) {
            if (e == null) {
                continue;
            }
            for (Origin o : store.originsByTaxMonth(e, validFrom, validTo)) {
                any |= record(new Detection(o, "PRIMARY_EMPLOYMENT", ref, Map.of("validFrom",
                        validFrom.toString()))).isPresent();
            }
        }
        return any;
    }

    /** US-PAY-053: a suspension (CONTRACT) or temporary transfer (TRANSFER) reaching back into paid periods. */
    public boolean interruptionChanged(UUID employment, LocalDate from, LocalDate to, String cause, String ref) {
        boolean any = false;
        for (Origin o : store.originsOverlapping(employment, from, to)) {
            any |= record(new Detection(o, cause, ref, Map.of("from", from.toString()))).isPresent();
        }
        return any;
    }

    /** T&amp;A retro delta lines of a locked period (paid from the target result's RETRO lines). */
    public boolean attendanceRetro(UUID employment, LocalDate originalPeriodStart, UUID targetResultId,
            UUID originalResultId, int items) {
        return store.originAt(employment, originalPeriodStart).map(o -> {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("targetResultId", targetResultId.toString());
            if (originalResultId != null) {
                detail.put("originalResultId", originalResultId.toString());
            }
            detail.put("items", items);
            return record(new Detection(o, "ATTENDANCE", "att:" + targetResultId + ":" + originalPeriodStart,
                    detail)).isPresent();
        }).orElse(false);
    }

    /** A legal pack changed values the approved runs used (P13-07): every employee of those runs. */
    public int legalPackChanged(List<UUID> runIds, long packVersion, LocalDate from) {
        int n = 0;
        for (Origin o : store.originsOfRuns(runIds)) {
            if (record(new Detection(o, "LEGAL_PACK", "pack:" + packVersion, Map.of("packVersion",
                    packVersion, "changedFrom", from.toString()))).isPresent()) {
                n++;
            }
        }
        return n;
    }

    /**
     * A tenant override set (version {@code overrideVersion}) changed legal values from {@code from}: the employees of
     * the given approved runs become retro cases (cause {@code LEGAL_PACK}, ref {@code override:<version>}).
     */
    public int legalOverrideChanged(List<UUID> runIds, int overrideVersion, LocalDate from) {
        int n = 0;
        for (Origin o : store.originsOfRuns(runIds)) {
            if (record(new Detection(o, "LEGAL_PACK", "override:" + overrideVersion, Map.of("overrideVersion",
                    overrideVersion, "changedFrom", from.toString()))).isPresent()) {
                n++;
            }
        }
        return n;
    }

    @PayTransactional(readOnly = true)
    public List<CaseView> list(UUID legalEntityId, UUID employmentId, String status, UUID targetRunId) {
        List<Case> rows = store.list(legalEntityId, employmentId, status == null || status.isBlank() ? null
                        : status.strip().toUpperCase(java.util.Locale.ROOT), targetRunId).stream()
                .filter(c -> authz.can(PayrollPermissions.RUN_VIEW, new AuthorizationTarget.LegalEntity(
                        c.legalEntityId())))
                .toList();
        return access.visible(rows, Case::employmentId, RetroService::window).stream().map(this::view).toList();
    }

    @PayTransactional
    public CaseView cancel(UUID id, String reason) {
        Case c = store.get(id, true)
                .filter(x -> access.canEmployee(PayrollPermissions.RUN_UPDATE, x.legalEntityId(), x.employmentId(),
                        window(x)))
                .orElseThrow(() -> ApiException.notFound("retro case", id));
        if (!"DETECTED".equals(c.status())) {
            throw ApiException.conflict("retro-case-not-open", "A " + c.status() + " retro case cannot be cancelled");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "Give the reason for cancelling the retro case");
        }
        store.cancel(id, reason.strip());
        return view(store.get(id, false).orElseThrow());
    }

    /** The retro report (US-PAY-086): component deltas by paying run, legal entity and origin months. */
    @PayTransactional(readOnly = true)
    public List<ItemView> report(UUID targetRunId, UUID legalEntityId, LocalDate fromMonth,
            LocalDate toMonth) {
        var rows = store.items(targetRunId, legalEntityId, fromMonth == null ? null : fromMonth.withDayOfMonth(1),
                toMonth == null ? null : toMonth.withDayOfMonth(1)).stream()
                .filter(i -> authz.can(PayrollPermissions.RUN_VIEW, new AuthorizationTarget.LegalEntity(
                        i.legalEntityId())))
                .toList();
        return access.visible(rows, RetroStore.ItemRow::employmentId, i -> PayAccess.Window.month(i.originMonth()))
                .stream().map(i -> new ItemView(i.id(), i.caseId(), i.employmentId(), i.legalEntityId(), i.originMonth(),
                        i.originRunId(), i.componentCode(), i.original(), i.recalculated(), i.delta(),
                        i.taxableDelta(), i.cause(), i.targetRunId(), i.status()))
                .toList();
    }

    /** A case concerns the employment in its origin month. */
    static PayAccess.Window window(Case c) {
        return PayAccess.Window.month(c.originPeriodMonth());
    }

    @SuppressWarnings("unchecked")
    CaseView view(Case c) {
        List<Map<String, Object>> refs = json.readValue(c.causeRefsJson(), List.class);
        return new CaseView(c.id(), c.employmentId(), c.personId(), c.legalEntityId(), c.originRunId(),
                c.originPayPeriodId(), c.originPeriodMonth(), c.causes(), refs, c.status(), c.targetRunId(),
                c.detectedAt(), c.resolvedAt(), c.note(), c.version());
    }
}
