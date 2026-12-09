package vn.yourhrm.payroll.internal.application.legal;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollGoldenPack;
import vn.yourhrm.payroll.api.PayrollGoldenPack.Verification;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * {@link PayrollLegalPackJobs}: filters the changed keys to those the payroll reads, marks calculated runs that are
 * not approved yet as stale and lists approved / paid / closed runs as retro candidates (P13-07).
 */
@Service
public class LegalPackJobService implements PayrollLegalPackJobs {

    private static final Logger log = LoggerFactory.getLogger(LegalPackJobService.class);

    /** Key families the kernel, the PIT and insurance rules read (PayrollLegalKeys, PitCapKeys, component caps). */
    static final List<String> PREFIXES = List.of("INSURANCE.", "PIT.", "TRADE_UNION.", "OT.", "salary.min_wage.");

    static final String STALE_REASON = "LEGAL_PACK";
    static final String OVERRIDE_STALE_REASON = "LEGAL_OVERRIDE";

    private static final List<String> OPEN = List.of("DRAFT", "CALCULATED", "SUBMITTED", "REJECTED");
    private static final List<String> APPROVED = List.of("APPROVED", "PAID", "CLOSED");

    private static final String AFFECTED = """
            select r.id, r.run_no, r.legal_entity_id, r.pay_group_id, p.period_start, p.period_end, r.status,
                   r.legal_pack_version
              from pay.payroll_run r
              join pay.pay_period p on p.tenant_id = r.tenant_id and p.id = r.pay_period_id
             where r.tenant_id = :t and r.calc_phase = 'DONE' and r.run_type <> 'COMPARISON'
               and r.status in (:statuses) and p.period_end >= :from
               and (r.%1$s is null or r.%1$s < :version)%2$s
             order by p.period_start, r.run_no
            """;

    private final PayDb db;
    private final BusinessClock clock;
    private final PayrollGoldenPack golden;
    private final vn.yourhrm.payroll.internal.application.retro.RetroService retroCases;

    public LegalPackJobService(PayDb db, BusinessClock clock, PayrollGoldenPack golden,
            vn.yourhrm.payroll.internal.application.retro.RetroService retroCases) {
        this.db = db;
        this.clock = clock;
        this.golden = golden;
        this.retroCases = retroCases;
    }

    /** The golden-pack gate of the version as the summary reports it (US-PAY-120, P17-02). */
    String goldenStatus(long packVersion) {
        Optional<Verification> v = golden.latest(packVersion);
        if (v.isEmpty()) {
            return "NOT_VERIFIED";
        }
        Verification x = v.get();
        if (!x.current()) {
            return "STALE";
        }
        if (x.blocking()) {
            return "BLOCKING";
        }
        return x.signoff() == null ? "PENDING_SIGNOFF" : x.signoff().decision();
    }

    /** The changed keys the payroll reads. */
    static Set<String> relevant(Set<String> changedKeys) {
        Set<String> out = new TreeSet<>();
        for (String k : changedKeys) {
            if (PayrollLegalKeys.REQUIRED.contains(k) || LegalParameters.MIN_WAGE_REGION_MAP.equals(k)
                    || PREFIXES.stream().anyMatch(k::startsWith)) {
                out.add(k);
            }
        }
        return out;
    }

    @Override
    @PayTransactional
    public Summary onLegalPackPublished(LegalParameterPackPublished event) {
        Set<String> keys = relevant(event.changedKeys());
        LocalDate from = event.changedFrom().stream().min(Comparator.naturalOrder()).orElse(clock.today());
        if (keys.isEmpty()) {
            return new Summary(event.packVersion(), keys, from, List.of(), List.of(), null);
        }
        UUID tenant = TenantContext.current().tenantId();
        List<AffectedRun> open = affected(tenant, OPEN, from, "legal_pack_version", event.packVersion(), null);
        markStale(tenant, open, STALE_REASON);
        List<AffectedRun> retro = affected(tenant, APPROVED, from, "legal_pack_version", event.packVersion(), null);
        // US-PAY-085 (P14-02): the employees of approved REGULAR / FINAL_SETTLEMENT runs become retro cases
        int cases = retroCases.legalPackChanged(retro.stream().map(AffectedRun::runId).toList(),
                event.packVersion(), from);
        String gate = goldenStatus(event.packVersion());
        log.info("Legal pack {} for payroll: {} relevant key(s) from {}, {} run(s) stale, {} retro candidate(s),"
                + " {} retro case(s), golden pack {}", event.packVersion(), keys.size(), from, open.size(),
                retro.size(), cases, gate);
        if (!"APPROVED".equals(gate)) {
            // the publish flow should have refused it (P17-02); the runs are handled anyway, payroll is told loudly
            log.warn("Legal pack {} reached payroll without an approved golden-pack verification ({})",
                    event.packVersion(), gate);
        }
        return new Summary(event.packVersion(), keys, from, open, retro, gate);
    }

    @Override
    @PayTransactional
    public OverrideSummary onOverridesActivated(OverridesActivated event) {
        Set<String> keys = relevant(event.changedKeys());
        LocalDate from = event.effectiveDate() == null ? clock.today() : event.effectiveDate();
        if (keys.isEmpty() || !event.tenantWide() && event.legalEntityIds().isEmpty()) {
            return new OverrideSummary(event.overrideVersion(), keys, from, List.of(), List.of());
        }
        UUID tenant = TenantContext.current().tenantId();
        Set<UUID> les = event.tenantWide() ? null : event.legalEntityIds();
        List<AffectedRun> open = affected(tenant, OPEN, from, "override_version", event.overrideVersion(), les);
        markStale(tenant, open, OVERRIDE_STALE_REASON);
        List<AffectedRun> retro = affected(tenant, APPROVED, from, "override_version", event.overrideVersion(), les);
        int cases = retroCases.legalOverrideChanged(retro.stream().map(AffectedRun::runId).toList(),
                event.overrideVersion(), from);
        log.info("Legal overrides v{} for payroll: {} relevant key(s) from {}, {} run(s) stale, {} retro candidate(s),"
                + " {} retro case(s)", event.overrideVersion(), keys.size(), from, open.size(), retro.size(), cases);
        return new OverrideSummary(event.overrideVersion(), keys, from, open, retro);
    }

    private void markStale(UUID tenant, List<AffectedRun> runs, String reason) {
        if (runs.isEmpty()) {
            return;
        }
        db.jdbc().sql("""
                        update pay.payroll_run
                           set is_stale = true, stale_reason = :reason, updated_at = now(), version = version + 1
                         where tenant_id = :t and id in (:ids) and not is_stale
                        """)
                .param("reason", reason).param("t", tenant)
                .param("ids", runs.stream().map(AffectedRun::runId).toList()).update();
    }

    /**
     * {@code column} is a fixed stamp column ({@code legal_pack_version} or {@code override_version});
     * {@code legalEntities} null = every legal entity of the tenant.
     */
    private List<AffectedRun> affected(UUID tenant, List<String> statuses, LocalDate from, String column,
            long version, Set<UUID> legalEntities) {
        var sql = db.jdbc().sql(AFFECTED.formatted(column,
                        legalEntities == null ? "" : "\n               and r.legal_entity_id in (:les)"))
                .param("t", tenant).param("statuses", statuses).param("from", from).param("version", version);
        if (legalEntities != null) {
            sql = sql.param("les", List.copyOf(legalEntities));
        }
        return sql
                .query((rs, n) -> new AffectedRun(rs.getObject("id", UUID.class), rs.getString("run_no"),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                        rs.getObject("period_start", LocalDate.class), rs.getObject("period_end", LocalDate.class),
                        rs.getString("status"), rs.getObject("legal_pack_version", Long.class)))
                .list();
    }
}
