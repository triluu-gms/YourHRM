package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.Assembled;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.PitOptions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler.RunScope;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService;
import vn.yourhrm.payroll.internal.application.legal.RunConfigSnapshotService.SealedSnapshot;
import vn.yourhrm.payroll.internal.application.pit.PitLedgerService;
import vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.pit.TaxCodes;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.run.RunChecks;
import vn.yourhrm.payroll.internal.domain.run.RunChunks;
import vn.yourhrm.payroll.internal.domain.run.RunChunks.Member;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.domain.run.RunSnapshot;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.AttResult;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.payroll.internal.infra.pit.PitFinalisationStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.people.api.PayeeBankAccounts;
import vn.yourhrm.people.api.StatutoryIdentities;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Calculates a payroll run (US-PAY-029/030, ADR-0009), snapshot first and in chunks, each chunk its own Payroll
 * transaction so a large run never holds one long transaction:
 * <ol>
 *   <li><b>Prepare</b> (one transaction, the run row locked): back to DRAFT, next {@code calc_seq}, the config snapshot
 *       sealed and its stamps written, the population taken, the attendance versions pinned (mirror rows, hold NONE),
 *       PROVISIONAL / FINAL decided, phase SNAPSHOTTING.</li>
 *   <li><b>Snapshot</b> per chunk: the kernel input of each employment is assembled once from the projections and
 *       recorded (every legal value, lookup and working day it read) into {@code run_input_snapshot}.</li>
 *   <li><b>Calculate</b> per chunk (phase CALCULATING): each snapshot is decoded and calculated, the PENDING PIT
 *       finalisation adjustment applied, the checks run, the results rewritten (run employee, lines, PIT withholding)
 *       and the change against the previous calculation recorded.</li>
 *   <li><b>Finish</b>: employments no longer in the population removed, totals, CALCULATED / DONE.</li>
 * </ol>
 * A failure leaves the run DRAFT with phase FAILED and the error; nothing half-written is ever CALCULATED. Synchronous
 * in the request (decision P11-08: no job queue yet).
 */
@Service
public class RunCalculator {

    /** Engine release and formula sandbox version stamped on the run (ADR-0029 §3). */
    public static final String CODE_VERSION = "pay-kernel/1.0+yfl/1";

    private static final Logger log = LoggerFactory.getLogger(RunCalculator.class);
    private static final Duration STUCK = Duration.ofMinutes(30);

    /** Component types of the kernel's own lines (seeded as system components, decision P11-09). */
    static final Map<String, String> SYSTEM_COMPONENTS = systemComponents();

    /** Line codes kept as year-to-date balances besides the run totals. */
    static final List<String> YTD_LINE_CODES = List.of(KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE,
            KernelCodes.TU_EE, RunResults.PIT_FINALISATION);

    /** What the preparation decided, carried through the chunk transactions. */
    record Plan(RunRow run, PeriodRow period, int calcSeq, int previousSeq, boolean recalculation,
            List<List<Member>> chunks, Map<UUID, AttResult> attendance, Map<String, String> levels,
            RunChecks.Thresholds thresholds, Map<String, UUID> components, boolean simulation) {
    }

    private final RunStore store;
    private final PayGroupStore groups;
    private final ProjectionStore projections;
    private final CalcInputAssembler assembler;
    private final RunConfigSnapshotService configs;
    private final PitLedgerService pitLedger;
    private final PitFinalisationStore finalisations;
    private final RunSupport support;
    private final RunSettings settings;
    private final AuthorizationService authz;
    private final ObjectProvider<StatutoryIdentities> identities;
    private final ObjectProvider<PayeeBankAccounts> payees;
    private final TransactionTemplate tx;
    private final RetroPay retroPay;
    private final SettlementPay settlementPay;
    private final vn.yourhrm.payroll.internal.application.retro.RetroService retroDetection;
    private int chunkSize = RunChunks.DEFAULT_SIZE;
    // Dev2 pay-p2: run scope / simulation (BR-PAY-073)
    private final RunScopePolicy scopes;
    // BR-PAY-013 (Dev1 pay-p2): rates of foreign-currency salaries kept per run; setter-injected (one touch point)
    private vn.yourhrm.payroll.internal.application.fx.FxService fx;

    @org.springframework.beans.factory.annotation.Autowired
    void fx(vn.yourhrm.payroll.internal.application.fx.FxService fx) {
        this.fx = fx;
    }

    RunCalculator(RunStore store, PayGroupStore groups, ProjectionStore projections, CalcInputAssembler assembler,
            RunConfigSnapshotService configs, PitLedgerService pitLedger, PitFinalisationStore finalisations,
            RunSupport support, RunSettings settings, AuthorizationService authz,
            ObjectProvider<StatutoryIdentities> identities, ObjectProvider<PayeeBankAccounts> payees,
            RetroPay retroPay, SettlementPay settlementPay,
            vn.yourhrm.payroll.internal.application.retro.RetroService retroDetection, RunScopePolicy scopes,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager) {
        this.scopes = scopes;
        this.payees = payees;
        this.retroPay = retroPay;
        this.settlementPay = settlementPay;
        this.retroDetection = retroDetection;
        this.store = store;
        this.groups = groups;
        this.projections = projections;
        this.assembler = assembler;
        this.configs = configs;
        this.pitLedger = pitLedger;
        this.finalisations = finalisations;
        this.support = support;
        this.settings = settings;
        this.authz = authz;
        this.identities = identities;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    // Dev4 pay-p2 (BR-PAY-086): People sources of inputs / orders copied to result_line.source_ref.sources
    private vn.yourhrm.payroll.internal.application.peopleevents.ResultLineSources lineSources;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void lineSources(vn.yourhrm.payroll.internal.application.peopleevents.ResultLineSources lineSources) {
        this.lineSources = lineSources;
    }

    // PAY-P2C-01: a locked system component a line needs (SI_ARREARS_RECOVERY) is seeded on first use
    private vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService catalogue;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void catalogue(vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService catalogue) {
        this.catalogue = catalogue;
    }

    /** Chunk size (tests and measurements); a person's employments are never split. */
    void chunkSize(int size) {
        this.chunkSize = size;
    }

    /**
     * NFR-PAY-001 (P2C): chunks calculated at the same time, each in its own Payroll transaction and thread (the
     * tenant context bound again). 1 = one after the other. Chunks never share an employment or a person
     * ({@link RunChunks}), so they never write the same rows; the run header is only touched by the short
     * {@code chunkDone} counter at the end of each chunk. Keep it below the Payroll connection pool size.
     */
    private int parallelism = 1;

    @org.springframework.beans.factory.annotation.Autowired
    void parallelism(@org.springframework.beans.factory.annotation.Value("${yhrm.payroll.calc.parallelism:1}")
            int parallelism) {
        this.parallelism = Math.max(1, parallelism);
    }

    /** Parallel chunks (tests and measurements). */
    void parallelismForTest(int parallelism) {
        this.parallelism = Math.max(1, parallelism);
    }

    private interface ChunkStep {
        void run(Plan plan, int chunkNo, List<Member> chunk);
    }

    /** Runs {@code step} over every chunk, each chunk in its own transaction, {@link #parallelism} at a time. */
    private void eachChunk(Plan plan, ChunkStep step) {
        List<List<Member>> chunks = plan.chunks();
        int threads = Math.min(parallelism, chunks.size());
        if (threads <= 1) {
            for (int i = 0; i < chunks.size(); i++) {
                int no = i + 1;
                List<Member> chunk = chunks.get(i);
                tx.executeWithoutResult(s -> step.run(plan, no, chunk));
            }
            return;
        }
        vn.yourhrm.shared.common.tenancy.TenantContext ctx = vn.yourhrm.shared.common.tenancy.TenantContext.current();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads,
                Thread.ofPlatform().name("pay-calc-", 0).daemon(true).factory());
        try {
            List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < chunks.size(); i++) {
                int no = i + 1;
                List<Member> chunk = chunks.get(i);
                futures.add(pool.submit(() -> vn.yourhrm.shared.common.tenancy.TenantContext.runWith(ctx,
                        () -> tx.executeWithoutResult(s -> step.run(plan, no, chunk)))));
            }
            RuntimeException first = null;
            for (java.util.concurrent.Future<?> f : futures) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    if (first == null) {
                        first = e.getCause() instanceof RuntimeException re ? re
                                : new IllegalStateException(e.getCause());
                        futures.forEach(x -> x.cancel(false)); // chunks not started yet are skipped
                    }
                } catch (java.util.concurrent.CancellationException e) {
                    // skipped after an earlier failure
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while calculating", e);
                }
            }
            if (first != null) {
                throw first;
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Calculates (or recalculates) the run; the caller reads the result afterwards. */
    public void calculate(UUID runId) {
        long t0 = System.nanoTime();
        Plan plan = tx.execute(s -> prepare(runId));
        try {
            long t1 = System.nanoTime();
            eachChunk(plan, this::snapshot);
            long t2 = System.nanoTime();
            tx.executeWithoutResult(s -> {
                store.phase(runId, "CALCULATING");
                store.deleteChanges(runId, plan.calcSeq());
            });
            eachChunk(plan, this::calculate);
            long t3 = System.nanoTime();
            tx.executeWithoutResult(s -> finish(plan));
            long t4 = System.nanoTime();
            int n = plan.chunks().stream().mapToInt(List::size).sum();
            log.info("Payroll run {} calculation {}: {} employments in {} chunks x{}: prepare {} ms, snapshot {} ms, "
                    + "calculate {} ms, finish {} ms", runId, plan.calcSeq(), n, plan.chunks().size(),
                    Math.min(parallelism, Math.max(1, plan.chunks().size())), (t1 - t0) / 1_000_000,
                    (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000, (t4 - t3) / 1_000_000);
        } catch (RuntimeException e) {
            log.warn("Calculation {} of payroll run {} failed", plan.calcSeq(), runId, e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            tx.executeWithoutResult(s -> store.failed(runId, message.length() > 2000 ? message.substring(0, 2000)
                    : message));
            if (e instanceof ApiException api) {
                throw api;
            }
            throw ApiException.unprocessable("calculation-failed", "The calculation failed: " + message);
        }
    }

    // ============================================================================================ prepare

    private Plan prepare(UUID runId) {
        RunRow run = store.run(runId, true)
                .filter(r -> authz.can(PayrollPermissions.RUN_UPDATE, new AuthorizationTarget.LegalEntity(
                        r.legalEntityId())))
                .orElseThrow(() -> ApiException.notFound("payroll run", runId));
        if (!RunLifecycle.CALCULABLE.contains(run.status())) {
            throw ApiException.conflict("run-not-calculable", "A " + run.status() + " run cannot be calculated");
        }
        if (("SNAPSHOTTING".equals(run.calcPhase()) || "CALCULATING".equals(run.calcPhase()))
                && run.calcStartedAt() != null && run.calcStartedAt().isAfter(Instant.now().minus(STUCK))) {
            throw ApiException.conflict("calculation-running", "The run is being calculated");
        }
        if (store.attVersions(runId, true).stream().anyMatch(v -> "ACTIVE".equals(v.holdStatus()))) {
            throw ApiException.conflict("holds-still-active", "The run still holds attendance versions; release them"
                    + " first");
        }
        PeriodRow period = groups.period(run.payPeriodId()).orElseThrow();
        if (!RunLifecycle.DRAFT.equals(run.status())) {
            store.toDraft(runId);
        }
        Map<UUID, Integer> previousSeqs = store.resultSeqs(runId);
        int previousSeq = previousSeqs.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        store.resetAttVersions(runId);
        int calcSeq = run.calcSeq() + 1;
        SealedSnapshot sealed = configs.seal(run.legalEntityId(), period.periodStart(), period.periodEnd(),
                PayrollLegalKeys.REQUIRED, run.runNo() + "#" + calcSeq);

        List<Member> population = population(run, period);
        // Dev2 pay-p2 (BR-PAY-073): a simulation claims no retro case (they stay for the live run)
        boolean simulation = scopes.simulation(runId);
        // US-PAY-085/086: detect, then take the open retro cases of the population (REGULAR / FINAL_SETTLEMENT)
        if (RetroPay.pays(run.runType()) && !simulation) {
            retroDetection.detectSystem(run.legalEntityId(), null);
        }
        if (!simulation) {
            retroPay.claim(run, period, population.stream().map(Member::employmentId).toList());
        }
        Map<UUID, AttResult> attendance = new HashMap<>();
        AttResult periodResult = null;
        if (RunTypes.usesAttendance(run.runType())) {
            Set<UUID> members = new java.util.HashSet<>();
            population.forEach(m -> members.add(m.employmentId()));
            for (AttResult r : store.currentAttResults(run.payGroupId(), period.periodStart())) {
                if (r.employmentId() == null) {
                    if (periodResult == null) {
                        periodResult = r;
                        store.insertAttVersion(runId, r.attPeriodId(), r.attResultId(), r.resultVersion(), "PERIOD",
                                "REGULAR", null, r.checksum());
                    }
                } else if (members.contains(r.employmentId()) && !attendance.containsKey(r.employmentId())) {
                    attendance.put(r.employmentId(), r);
                    store.insertAttVersion(runId, r.attPeriodId(), r.attResultId(), r.resultVersion(), "EMPLOYMENT",
                            "REGULAR".equals(r.kind()) ? "EARLY_CLOSE" : r.kind(), r.employmentId(), r.checksum());
                }
            }
            if (periodResult != null) {
                for (UUID emp : members) {
                    attendance.putIfAbsent(emp, periodResult);
                }
            }
        }
        String mode;
        if (RunTypes.COMPARISON.equals(run.runType()) || simulation) {
            mode = "PROVISIONAL";
        } else if (RunTypes.requiresAttendance(run.runType())) {
            mode = periodResult != null && ("CLOSED".equals(periodResult.periodStatus())
                    || "LOCKED".equals(periodResult.periodStatus())) ? "FINAL" : "PROVISIONAL";
        } else {
            mode = "FINAL";
        }
        List<List<Member>> chunks = RunChunks.split(population, chunkSize);
        store.startCalculation(runId, calcSeq, mode, chunks.size(), sealed.id(), sealed.legalPackId(),
                sealed.legalPackVersion(), sealed.overrideVersion(), sealed.configVersion(), CODE_VERSION);
        RunRow started = store.run(runId, false).orElseThrow();
        return new Plan(started, period, calcSeq, previousSeq, !previousSeqs.isEmpty(), chunks, attendance,
                settings.levels(run.legalEntityId(), period.periodEnd()),
                settings.thresholds(run.legalEntityId(), period.periodEnd()),
                store.componentIds(SYSTEM_COMPONENTS), simulation);
    }

    /** Who the run pays (decision P11-01). */
    private List<Member> population(RunRow run, PeriodRow period) {
        Map<UUID, Member> out = new LinkedHashMap<>();
        String type = run.runType();
        if (RunTypes.FINAL_SETTLEMENT.equals(type)) {
            store.settlementEmployment(run.finalSettlementId(), run.legalEntityId())
                    .ifPresent(m -> out.put(m.employmentId(), m));
        } else if (RunTypes.inputsOnly(type)) {
            if (!RunTypes.finalisationOnly(type, run.subtypeCode())) {
                // US-PAY-084 (P14-01): a run with enabled components pays the chosen employees of the pay group,
                // otherwise those with variable inputs of the run type
                if (run.enabledComponents() != null && !run.enabledComponents().isEmpty()) {
                    store.payGroupPopulation(run.payGroupId(), period.periodStart(), period.periodEnd())
                            .forEach(m -> out.putIfAbsent(m.employmentId(), m));
                } else {
                    store.inputPopulation(run.payPeriodId(), run.legalEntityId(), RunTypes.inputRunType(type))
                            .forEach(m -> out.putIfAbsent(m.employmentId(), m));
                }
                PopulationFilter filter = PopulationFilter.fromMap(run.populationFilterJson() == null ? null
                        : support.read(run.populationFilterJson(), Map.class));
                if (!filter.isEmpty()) {
                    Map<UUID, RunStore.PopulationFacts> facts = store.populationFacts(out.keySet());
                    out.keySet().removeIf(e -> {
                        RunStore.PopulationFacts f = facts.get(e);
                        return f == null || !filter.matches(new PopulationFilter.Facts(e, f.orgUnitId(),
                                f.workerCategoryCode(), f.employeeCategoryCode()));
                    });
                }
            }
            if (RunTypes.consumesPitFinalisation(type, run.subtypeCode())) {
                store.finalisationPopulation(run.legalEntityId()).forEach(m -> out.putIfAbsent(m.employmentId(), m));
            }
        } else {
            store.payGroupPopulation(run.payGroupId(), period.periodStart(), period.periodEnd())
                    .forEach(m -> out.putIfAbsent(m.employmentId(), m));
        }
        scopes.restrict(run, out);                             // Dev2 pay-p2: REGULAR subset / single (BR-PAY-073)
        return new ArrayList<>(out.values());
    }

    // ============================================================================================ pass 1

    private void snapshot(Plan plan, int chunkNo, List<Member> chunk) {
        RunRow run = plan.run();
        for (Member m : chunk) {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("runId", run.id());
            header.put("employmentId", m.employmentId());
            header.put("personId", m.personId());
            header.put("calcSeq", plan.calcSeq());
            header.put("chunkNo", chunkNo);
            Map<String, Object> sources = new LinkedHashMap<>();
            Map<String, Object> payload;
            try {
                ProfileRow profile = projections.profile(m.employmentId()).orElseThrow(() -> new CalcError(
                        "employment-unknown", "Payroll knows nothing of employment " + m.employmentId()));
                header.put("orgUnitId", profile.orgUnitId());
                header.put("payBasis", profile.payBasis());
                header.put("leftBeforePeriod", profile.endDate() != null
                        && profile.endDate().isBefore(plan.period().periodStart()));
                RunScope scope = new RunScope(RunTypes.inputRunType(run.runType()), RunTypes.inputsOnly(run.runType()),
                        e -> plan.attendance().get(e), run.enabledComponents() == null ? null
                                : Set.copyOf(run.enabledComponents()));
                Assembled a = assembler.assemble(profile, plan.period(), null,
                        new PitOptions(run.pitMonthMode(), run.id()), scope);
                RetroPay.Outcome retro = retroPay.deltas(run, m.employmentId(), m.personId(), profile,
                        a.attResultId(), plan.components());
                if (!retro.header().isEmpty()) {
                    header.put("retro", retro.header());
                }
                // US-PAY-087: the items of the leaver's final settlement
                SettlementPay.Outcome settlement = settlementPay.items(run, m.employmentId(), a.input());
                if (!settlement.items().isEmpty()) {
                    header.put("settlementItems", settlement.items());
                }
                List<CalcInput.Adjustment> adjustments = new ArrayList<>(retro.adjustments());
                adjustments.addAll(settlement.adjustments());
                RunSnapshot.Recorder rec = new RunSnapshot.Recorder(adjustments.isEmpty() ? a.input()
                        : a.input().withAdjustments(adjustments));
                try {
                    PayrollKernel.calculate(rec.input());
                } catch (CalcError e) {
                    header.put("kernelError", e.code());
                }
                header.put("salaryRecordIds", a.salaryRecordIds());
                header.put("attResultId", a.attResultId());
                header.put("attResultVersion", a.attResultVersion());
                header.put("variableInputIds", a.variableInputIds());
                header.put("insuranceKnown", a.insuranceKnown());
                header.put("costCentreId", a.costCentreId());
                header.put("probationPayAfterEnd", a.probationPayAfterEnd() == null ? null
                        : a.probationPayAfterEnd().toString());
                header.put("notes", a.notes());
                if (!a.fx().isEmpty()) { // BR-PAY-013 (Dev1 pay-p2): the rates of foreign-currency salaries
                    header.put("fx", a.fx().stream().map(f -> {
                        Map<String, Object> x = new LinkedHashMap<>();
                        x.put("salaryRecordId", f.salaryRecordId());
                        x.put("currency", f.fromCurrency());
                        x.put("rateType", f.rateType());
                        x.put("rateDate", f.rateDate().toString());
                        x.put("rate", f.rate());
                        x.put("source", f.source());
                        if (f.defaultPolicy()) {
                            x.put("defaultPolicy", true);
                        }
                        return (Object) x;
                    }).toList());
                    if (a.fx().stream().anyMatch(f -> f.defaultPolicy())) { // PAY-P2-02: WARN FX_DEFAULT_POLICY
                        header.put("fxDefaultPolicy", true);
                    }
                }
                fx.record(run.id(), m.employmentId(), plan.calcSeq(), a.fx());
                sources.put("salary_records", a.salaryRecordIds());
                sources.put("attendance", a.attResultId() == null ? List.of()
                        : List.of(Map.of("result_id", a.attResultId(), "version", a.attResultVersion())));
                sources.put("variable_inputs", a.variableInputIds());
                if (RunTypes.consumesPitFinalisation(run.runType(), run.subtypeCode())) {
                    List<PitFinalisationStore.Line> lines = finalisations.pendingAdjustments(m.employmentId());
                    if (!lines.isEmpty()) {
                        BigDecimal payable = BigDecimal.ZERO;
                        BigDecimal refund = BigDecimal.ZERO;
                        List<UUID> ids = new ArrayList<>();
                        for (PitFinalisationStore.Line l : lines) {
                            ids.add(l.id());
                            payable = payable.add(nz(l.payable()));
                            refund = refund.add(nz(l.refund()));
                        }
                        Map<String, Object> f = new LinkedHashMap<>();
                        f.put("lineIds", ids);
                        f.put("payable", payable);
                        f.put("refund", refund);
                        header.put("pitFinalisation", f);
                        sources.put("pit_finalisation_lines", ids);
                    }
                }
                payload = RunSnapshot.encode(rec, a.formulas(), header);
            } catch (CalcError | ApiException | IllegalStateException e) {
                header.put("error", e instanceof CalcError c ? c.code()
                        : e instanceof ApiException x ? x.code() : "assembly-failed");
                header.put("message", String.valueOf(e.getMessage()));
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("format", RunSnapshot.FORMAT);
                p.put("header", header);
                @SuppressWarnings("unchecked")
                Map<String, Object> normalised = (Map<String, Object>) CanonicalJson.normalise(p);
                payload = normalised;
            }
            RunSnapshot.Sealed sealed = RunSnapshot.seal(payload);
            store.insertSnapshot(run.id(), run.periodMonth(), m.employmentId(), plan.calcSeq(), sealed.json(),
                    sealed.sha256(), sources);
        }
    }

    // ============================================================================================ pass 2

    private void calculate(Plan plan, int chunkNo, List<Member> chunk) {
        RunRow run = plan.run();
        List<UUID> employments = chunk.stream().map(Member::employmentId).toList();
        Map<UUID, RunStore.Snapshot> snapshots = store.snapshots(run.id(), run.periodMonth(), plan.calcSeq(),
                employments);
        Map<UUID, Map<String, BigDecimal>> previous = plan.recalculation()
                ? store.componentAmounts(run.id(), run.periodMonth(), employments) : Map.of();
        store.deleteResults(run.id(), employments);

        Set<UUID> persons = new LinkedHashSet<>();
        chunk.forEach(m -> persons.add(m.personId()));
        LocalDate bankDate = run.paymentDate() != null ? run.paymentDate() : plan.period().periodEnd();
        Set<UUID> banked = banked(persons, bankDate);
        Map<UUID, Integer> accounts = accountCounts(persons, bankDate);
        // PAY-P2-35: retro of a reversed month already paid later (REGULAR re-payment of that month, PAY-P2-33)
        Map<UUID, BigDecimal> retroOfReversed = RunTypes.REGULAR.equals(run.runType())
                ? store.retroPaidOnReversedOrigin(run.payPeriodId(), employments) : Map.of();
        Map<UUID, StatutoryIdentities.Identity> who = identities(persons, run.legalEntityId());
        Map<UUID, BigDecimal> previousNets = store.previousNets(employments, run.periodMonth());
        boolean regular = RunTypes.REGULAR.equals(run.runType());
        Map<String, UUID> components = new HashMap<>(plan.components());
        Map<UUID, Map<String, List<Map<String, Object>>>> traced = lineSources == null ? Map.of()
                : lineSources.sources(run.payPeriodId(), run.periodMonth(), run.runType(), employments);

        for (Member m : chunk) {
            RunStore.Snapshot snap = snapshots.get(m.employmentId());
            if (snap == null) {
                throw new IllegalStateException("No input snapshot for employment " + m.employmentId());
            }
            RunSupport.Evaluation ev = support.evaluate(support.payload(snap.payload()), plan.period().periodStart());
            Map<String, Object> header = ev.header();
            UUID orgUnit = header.get("orgUnitId") == null ? null : UUID.fromString(header.get("orgUnitId")
                    .toString());
            UUID costCentre = header.get("costCentreId") == null ? null
                    : UUID.fromString(header.get("costCentreId").toString());
            List<RunChecks.Finding> findings;
            String status;
            CalcResult r = ev.result();
            if (ev.failed()) {
                findings = RunChecks.error(ev.errorCode(), ev.errorMessage(), plan.levels());
                status = RunChecks.status(true, findings);
            } else {
                StatutoryIdentities.Identity id = who.get(m.personId());
                boolean identitiesKnown = identities.getIfAvailable() != null;
                boolean insured = r.contributions().stream()
                        .anyMatch(c -> "SI".equals(c.type()) && "CONTRIBUTE".equals(c.status()));
                RunChecks.EmployeeFacts facts = new RunChecks.EmployeeFacts(banked.contains(m.personId()),
                        identitiesKnown ? TaxCodes.problem(id == null ? null : id.taxCode()).orElse(null) : null,
                        !identitiesKnown || id != null && id.siNumber() != null && !id.siNumber().isBlank(), insured,
                        Boolean.TRUE.equals(header.get("leftBeforePeriod")),
                        Boolean.TRUE.equals(header.get("insuranceKnown")), previousNets.get(m.employmentId()),
                        regular, header.get("probationPayAfterEnd") == null ? null
                                : LocalDate.parse(header.get("probationPayAfterEnd").toString()),
                        Boolean.TRUE.equals(header.get("fxDefaultPolicy")));
                findings = new ArrayList<>(RunChecks.employee(r, facts, plan.thresholds(), plan.levels()));
                // PAY-P2-19 (Dev3 pay-p2): ORIGIN_MONTH without the origin month's legal values (close rule too)
                findings.addAll(RunChecks.pitRetroOriginParamsMissing(
                        RetroPay.pitRetroParamsMissing(header.get("retro")), plan.levels()));
                // BR-PAY-111 / PAY-P2-25: more than 2 salary accounts in People blocks the employee
                findings = RunChecks.withAccountLimit(findings, accounts.getOrDefault(m.personId(), 0),
                        r.totals().net(), plan.levels());
                findings.addAll(RunChecks.retroPaidOnReversedOrigin(retroOfReversed.get(m.employmentId()),
                        plan.levels()));
                status = RunChecks.status(false, findings);
            }
            String basis = payBasis(r, header);
            BigDecimal zero = BigDecimal.ZERO;
            RunStore.NewEmployee e = r == null
                    ? new RunStore.NewEmployee(m.employmentId(), m.personId(), run.legalEntityId(), orgUnit, costCentre,
                            chunkNo, plan.calcSeq(), snap.id(), status, basis, zero, zero, zero, zero, zero, zero, zero, zero,
                            findings, List.of(), null, List.of())
                    : new RunStore.NewEmployee(m.employmentId(), m.personId(), run.legalEntityId(), orgUnit, costCentre,
                            chunkNo, plan.calcSeq(), snap.id(), status, basis, r.totals().gross(), r.totals().taxableIncome(),
                            r.totals().employeeInsurance(), r.totals().employerInsurance(), r.totals().pit(),
                            r.totals().deductions(), r.totals().net(),
                            r.totals().gross().add(r.totals().employerInsurance()), findings, r.contributions(),
                            RunResults.sha256(r), r.recoveries());
            UUID runEmployeeId = store.insertEmployee(run.id(), run.periodMonth(), e);
            Map<String, BigDecimal> current = Map.of();
            if (r != null) {
                List<RunStore.NewLine> lines = new ArrayList<>();
                int seq = 0;
                for (CalcResult.Line l : r.lines()) {
                    UUID componentId = components.get(l.code());
                    if (componentId == null) {
                        if (catalogue != null
                                && vn.yourhrm.payroll.internal.domain.component.LockedFlags.locked(l.code())) {
                            catalogue.ensureLockedSystemComponent(l.code());
                        }
                        components = store.componentIds(Map.of());
                        componentId = components.get(l.code());
                        if (componentId == null) {
                            throw new IllegalStateException("Unknown pay component " + l.code());
                        }
                    }
                    Map<String, Object> src = new LinkedHashMap<>();
                    src.put("kind", l.kind());
                    src.put("detail", l.detail());
                    List<Map<String, Object>> people = traced.getOrDefault(m.employmentId(), Map.of()).get(l.code());
                    if (people != null) {
                        src.put("sources", people);
                    }
                    lines.add(new RunStore.NewLine(componentId, l.code(), ++seq, l.segmentFrom(), l.segmentTo(),
                            l.quantity(), l.rate(), l.amount(), l.amountUnrounded(), l.taxable(), l.exempt(), src));
                }
                store.insertLines(run.id(), runEmployeeId, m.employmentId(), run.periodMonth(), lines);
                if (r.pit() != null && !RunTypes.COMPARISON.equals(run.runType()) && !plan.simulation()) {
                    pitLedger.record(new PitLedgerService.Posting(run.id(), runEmployeeId, m.employmentId(),
                            m.personId(), run.legalEntityId(), run.legalPackVersion() == null ? 0L
                                    : run.legalPackVersion(), r.pit()));
                }
                current = RunResults.byComponent(r.lines());
            }
            if (plan.recalculation()) {
                for (RunResults.Change c : RunResults.changes(previous.get(m.employmentId()), current)) {
                    store.insertChange(run.id(), plan.calcSeq(), plan.previousSeq(), m.employmentId(), c.kind(),
                            c.componentCode(), c.previous(), c.current(), c.delta());
                }
            }
        }
        store.chunkDone(run.id());
    }

    private void finish(Plan plan) {
        RunRow run = plan.run();
        List<UUID> removed = store.resultSeqs(run.id()).entrySet().stream()
                .filter(x -> x.getValue() < plan.calcSeq()).map(Map.Entry::getKey).toList();
        if (!removed.isEmpty()) {
            Map<UUID, Map<String, BigDecimal>> amounts = store.componentAmounts(run.id(), run.periodMonth(), removed);
            for (UUID emp : removed) {
                for (RunResults.Change c : RunResults.changes(amounts.getOrDefault(emp, Map.of()), null)) {
                    store.insertChange(run.id(), plan.calcSeq(), plan.previousSeq(), emp, c.kind(), c.componentCode(),
                            c.previous(), c.current(), c.delta());
                }
            }
            store.deleteResults(run.id(), removed);
        }
        store.calculated(run.id());
        support.published(store.run(run.id(), false).orElseThrow(), RunLifecycle.CALCULATED, RunLifecycle.DRAFT,
                null);
    }

    /**
     * Persons with an ACTIVE salary account on the payment date (BANK_MISSING, BR-PAY-074), read from People like
     * the bank file does ({@link PayeeBankAccounts}), so the check and the file agree (FE-BUG-003). The local
     * projection is only the fallback when People is not deployed.
     */
    private Set<UUID> banked(Set<UUID> persons, LocalDate asOf) {
        PayeeBankAccounts people = payees.getIfAvailable();
        if (people == null || persons.isEmpty()) {
            return store.personsWithBank(persons, asOf);
        }
        return people.personsWithActiveAccount(persons, asOf);
    }

    /** ACTIVE salary accounts per person on the payment date (PAY-P2-25), from People like {@link #banked}. */
    private Map<UUID, Integer> accountCounts(Set<UUID> persons, LocalDate asOf) {
        PayeeBankAccounts people = payees.getIfAvailable();
        if (persons.isEmpty()) {
            return Map.of();
        }
        return people == null ? store.bankAccountCounts(persons, asOf) : people.activeAccountCounts(persons, asOf);
    }

    private Map<UUID, StatutoryIdentities.Identity> identities(Set<UUID> persons, UUID legalEntityId) {
        StatutoryIdentities ids = identities.getIfAvailable();
        if (ids == null || persons.isEmpty()) {
            return Map.of();
        }
        try {
            return ids.identities(persons, "pay.RUN_CHECKS", legalEntityId);
        } catch (RuntimeException e) {
            log.warn("Statutory identities unavailable for the run checks: {}", e.getMessage());
            return Map.of();
        }
    }

    private static String payBasis(CalcResult r, Map<String, Object> header) {
        String basis = null;
        if (r != null && !r.segments().isEmpty()) {
            basis = r.segments().getLast().payBasis();
        }
        if (basis == null) {
            basis = Optional.ofNullable(header.get("payBasis")).map(Object::toString).orElse("GROSS");
        }
        return "NET".equals(basis) ? "NET" : "GROSS";
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static Map<String, String> systemComponents() {
        Map<String, String> m = new LinkedHashMap<>();
        for (String c : List.of(KernelCodes.BASE_SALARY, KernelCodes.LEAVE_PAY, KernelCodes.OT_PAY,
                KernelCodes.NIGHT_PAY, KernelCodes.SUSPENSION_UNPAID, KernelCodes.WAGE_PROTECTION)) {
            m.put(c, "EARNING");
        }
        for (String c : List.of(KernelCodes.UNPAID_DEDUCTION, KernelCodes.SI_LEAVE_DAYS,
                KernelCodes.PIT_EMPLOYER_BORNE, KernelCodes.NET_PAY)) {
            m.put(c, "INFORMATION");
        }
        for (String c : List.of(KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE, KernelCodes.TU_EE,
                KernelCodes.PIT, RunResults.PIT_FINALISATION)) {
            m.put(c, "DEDUCTION");
        }
        for (String c : List.of(KernelCodes.SI_ER, KernelCodes.HI_ER, KernelCodes.UI_ER, KernelCodes.OA_OD_ER,
                KernelCodes.TU_ER)) {
            m.put(c, "EMPLOYER_CONTRIBUTION");
        }
        m.putAll(vn.yourhrm.payroll.internal.domain.settlement.SettlementItems.COMPONENTS);
        return Map.copyOf(m);
    }

    static LocalDate month(LocalDate d) {
        return d.withDayOfMonth(1);
    }
}
