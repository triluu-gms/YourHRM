package vn.yourhrm.payroll.internal.application.lookup;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.component.ApprovedRunGuard;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.domain.component.RunUsage;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.ActivationPlan;
import vn.yourhrm.payroll.internal.domain.component.VersionTimeline.Dated;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRow;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRules;
import vn.yourhrm.payroll.internal.domain.lookup.LookupRules.RowInput;
import vn.yourhrm.payroll.internal.domain.lookup.LookupTableDef;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore;
import vn.yourhrm.payroll.internal.infra.component.ConfigUsageStore.VersionUsage;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore.TableRow;
import vn.yourhrm.payroll.internal.infra.lookup.LookupStore.VersionRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Lookup tables of the formula engine (BR-PAY-005, US-PAY-004): KEYED tables read with {@code LOOKUP} (1-3 typed
 * keys), BANDS tables read with {@code BRACKET}.
 *
 * <ul>
 * <li>A table has a stable code (one namespace with pay scales, decision P6-03), names, a kind and its types. The
 * kind and types are fixed once a version has rows or was published; there is no delete (formulas refer to codes),
 * only INACTIVE.
 * <li>Versions are effective-dated, {@code DRAFT -> PUBLISHED -> RETIRED}, like formula versions. A DRAFT's dates and
 * rows can change; publishing freezes its rows and their canonical SHA-256 (the database refuses any later change).
 * Two PUBLISHED versions never overlap; with {@code closeOpenEnded} an earlier open-ended version (or one ending where
 * the new one ends) is ended on the new start date.
 * <li>Approved runs are never altered (BR-PAY-004): ending or retiring a version is refused with 409
 * {@code version-used-by-approved-run} when the config snapshot of a submitted or approved run embedded it for a day
 * the change would take away ({@link ApprovedRunGuard}).
 * </ul>
 */
@Service
public class LookupTableService {

    public record TableInput(String code, String nameVi, String nameEn, String kind, List<String> keyTypes,
            String valueType) {
    }

    public record TableView(UUID id, String code, String nameVi, String nameEn, String kind, List<String> keyTypes,
            String valueType, String referenceKind, String status, int version) {
    }

    /**
     * A version as entered: dates, and either rows or a version to copy the rows from (neither: no rows yet).
     */
    public record VersionInput(LocalDate validFrom, LocalDate validTo, List<RowInput> rows, UUID copyFromVersionId) {
    }

    public record RowView(int rowNo, List<String> keys, Object value, BigDecimal from, BigDecimal to,
            BigDecimal rate, BigDecimal fixed) {
    }

    public record RunUsageView(UUID runId, String runNo, String status, LocalDate periodFrom, LocalDate periodTo) {
    }

    public record VersionView(UUID id, UUID tableId, int versionNo, LocalDate validFrom, LocalDate validTo,
            String status, int rowCount, String rowsSha256, Instant publishedAt, UUID publishedBy, int version,
            List<RowView> rows, List<RunUsageView> usedBy) {
    }

    public record TableDetail(TableView table, List<VersionView> versions) {
    }

    /** A published version plus the version its publication ended, if any. */
    public record PublishResult(VersionView published, VersionView ended) {
    }

    private final LookupStore store;
    private final ConfigUsageStore usageStore;

    public LookupTableService(LookupStore store, ConfigUsageStore usageStore) {
        this.store = store;
        this.usageStore = usageStore;
    }

    // ============================================================================================ tables

    @PayTransactional(readOnly = true)
    public List<TableView> list(String status) {
        String st = status == null || status.isBlank() ? null : ComponentRules.status(status, null);
        return store.tables(st).stream().map(LookupTableService::view).toList();
    }

    /** The table with every version (without rows) and the protected runs that used each. */
    @PayTransactional(readOnly = true)
    public TableDetail get(UUID id) {
        TableRow t = load(id);
        Map<UUID, List<RunUsageView>> usage = usages(id, null);
        return new TableDetail(view(t), store.versions(id).stream()
                .map(v -> view(v, null, usage.getOrDefault(v.id(), List.of()))).toList());
    }

    @PayTransactional
    public TableView create(TableInput in) {
        LookupTableDef def = LookupRules.definition(in.code(), in.nameVi(), in.nameEn(), in.kind(), in.keyTypes(),
                in.valueType());
        if (store.payScaleCodeTaken(def.code())) {
            throw ApiException.conflict("table-code-taken", "Code " + def.code() + " is already a pay scale;"
                    + " LOOKUP reads pay scales and lookup tables by one code (P6-03)");
        }
        return view(load(store.insertTable(def)));
    }

    /**
     * Changes names and status; the kind and types only while no version has rows or was published (409
     * {@code table-definition-frozen}). The code never changes.
     */
    @PayTransactional
    public TableView update(UUID id, TableInput in, String status, int version) {
        TableRow current = lock(id);
        if (in.code() != null && !in.code().isBlank() && !LookupRules.code(in.code()).equals(current.def().code())) {
            throw ApiException.conflict("table-code-immutable", "The code of a lookup table never changes ("
                    + current.def().code() + "): formulas refer to it");
        }
        LookupTableDef def = LookupRules.definition(current.def().code(), in.nameVi(), in.nameEn(),
                in.kind() == null ? current.def().kind().name() : in.kind(),
                in.keyTypes() == null ? current.def().keyTypes().stream().map(Enum::name).toList() : in.keyTypes(),
                in.valueType() == null ? current.def().valueType().name() : in.valueType());
        boolean typesChanged = def.kind() != current.def().kind() || !def.keyTypes().equals(current.def().keyTypes())
                || def.valueType() != current.def().valueType();
        if (typesChanged && store.versions(id).stream().anyMatch(v -> v.rowCount() > 0 || !"DRAFT".equals(v.status()))) {
            throw ApiException.conflict("table-definition-frozen", "The kind and types of lookup table "
                    + current.def().code() + " are fixed once a version has rows; create a new table instead");
        }
        String st = ComponentRules.status(status, current.status());
        if (!store.updateTable(id, def, st, version)) {
            throw stale("lookup table");
        }
        return view(load(id));
    }

    // ============================================================================================ versions

    /** A version with its rows and the protected runs that used it. */
    @PayTransactional(readOnly = true)
    public VersionView version(UUID tableId, UUID versionId) {
        load(tableId);
        VersionRow v = loadVersion(tableId, versionId);
        return view(v, store.rows(versionId), usages(tableId, versionId).getOrDefault(versionId, List.of()));
    }

    /** The PUBLISHED version in force on {@code date}, with its rows (404 {@code no-version-in-force}). */
    @PayTransactional(readOnly = true)
    public VersionView inForce(UUID tableId, LocalDate date) {
        TableRow t = load(tableId);
        if (date == null) {
            throw ApiException.unprocessable("date-required", "The date is required");
        }
        List<VersionRow> published = published(tableId);
        Dated hit = VersionTimeline.inForce(published.stream().map(LookupTableService::dated).toList(), date)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "no-version-in-force",
                        "Lookup table " + t.def().code() + " has no PUBLISHED version on " + date));
        return version(tableId, hit.id());
    }

    @PayTransactional
    public VersionView createVersion(UUID tableId, VersionInput in) {
        TableRow t = lock(tableId);
        EffectivePeriod period = new EffectivePeriod(in.validFrom(), in.validTo());
        if (in.rows() != null && in.copyFromVersionId() != null) {
            throw ApiException.unprocessable("rows-or-copy", "Give either rows or copyFromVersionId, not both");
        }
        List<LookupRow> rows = in.rows() == null ? null : LookupRules.rows(t.def(), in.rows());
        UUID id = store.insertVersion(tableId, period);
        if (rows != null) {
            store.replaceRows(id, t.def(), rows, 0);
        } else if (in.copyFromVersionId() != null) {
            loadVersion(tableId, in.copyFromVersionId());
            store.copyRows(in.copyFromVersionId(), id);
        }
        return version(tableId, id);
    }

    /** Replaces the dates and, when given, the rows of a DRAFT. */
    @PayTransactional
    public VersionView updateVersion(UUID tableId, UUID versionId, VersionInput in, int version) {
        TableRow t = lock(tableId);
        VersionRow current = loadVersion(tableId, versionId);
        requireDraft(current, "changed");
        EffectivePeriod period = new EffectivePeriod(in.validFrom(), in.validTo());
        if (!store.updateDraftPeriod(versionId, period, version)) {
            throw stale("lookup table version");
        }
        if (in.rows() != null && !store.replaceRows(versionId, t.def(), LookupRules.rows(t.def(), in.rows()),
                version + 1)) {
            throw stale("lookup table version");
        }
        return version(tableId, versionId);
    }

    @PayTransactional
    public void deleteVersion(UUID tableId, UUID versionId, int version) {
        lock(tableId);
        requireDraft(loadVersion(tableId, versionId), "deleted");
        if (!store.deleteDraft(versionId, version)) {
            throw stale("lookup table version");
        }
    }

    /**
     * DRAFT to PUBLISHED: needs an ACTIVE table and at least one row (bands contiguous); freezes the rows and their
     * hash. Refused when another PUBLISHED version overlaps, unless {@code closeOpenEnded} can end it on this version's
     * start date and no protected run used it on or after that date.
     */
    @PayTransactional
    public PublishResult publish(UUID tableId, UUID versionId, int version, boolean closeOpenEnded) {
        TableRow t = lock(tableId);
        if (!"ACTIVE".equals(t.status())) {
            throw ApiException.conflict("table-inactive", "Lookup table " + t.def().code()
                    + " is INACTIVE; reactivate it before publishing a version");
        }
        VersionRow candidate = loadVersion(tableId, versionId);
        requireDraft(candidate, "published");
        if (candidate.version() != version) {
            throw stale("lookup table version");
        }
        List<LookupRow> rows = store.rows(versionId);
        if (rows.isEmpty()) {
            throw ApiException.unprocessable("rows-required", "A version needs at least one row to be published");
        }
        if (t.def().kind() == LookupTableDef.Kind.BANDS) {
            List<String> problems = Band.problems(rows.stream().map(LookupRow::band).toList());
            if (!problems.isEmpty()) {
                throw ApiException.unprocessable("invalid-bands", "The bands are not contiguous: " + problems);
            }
        }
        List<VersionRow> published = published(tableId);
        ActivationPlan plan = VersionTimeline.planActivation(dated(candidate),
                published.stream().map(LookupTableService::dated).toList(), closeOpenEnded);
        if (!plan.allowed()) {
            throw new ApiException(HttpStatus.CONFLICT, "lookup-version-overlap", "The dates overlap "
                    + plan.conflicts().size() + " PUBLISHED version(s) of lookup table " + t.def().code()
                    + "; retire them, or publish with closeOpenEnded to end an open-ended one",
                    Map.of("conflicts", plan.conflicts().stream().map(Dated::id).toList()));
        }
        VersionView ended = null;
        if (plan.toClose() != null) {
            VersionRow predecessor = loadVersion(tableId, plan.toClose().id());
            LocalDate end = candidate.period().validFrom();
            requireUnchangedForRuns(t, predecessor, predecessor.period().endingOn(end), "ended on " + end);
            store.endVersion(predecessor.id(), end);
            ended = version(tableId, predecessor.id());
        }
        if (!store.publish(versionId, LookupRules.rowsSha256(t.def(), rows), rows.size(), version)) {
            throw stale("lookup table version");
        }
        return new PublishResult(version(tableId, versionId), ended);
    }

    /** PUBLISHED to RETIRED, unless a protected run used it (409 {@code version-used-by-approved-run}). */
    @PayTransactional
    public VersionView retire(UUID tableId, UUID versionId, int version) {
        TableRow t = lock(tableId);
        VersionRow current = loadVersion(tableId, versionId);
        if (!"PUBLISHED".equals(current.status())) {
            throw ApiException.conflict("version-not-published",
                    "Only a PUBLISHED version can be retired; this one is " + current.status());
        }
        requireUnchangedForRuns(t, current, null, "retired");
        if (!store.retire(versionId, version)) {
            throw stale("lookup table version");
        }
        return version(tableId, versionId);
    }

    // ============================================================================================ helpers

    private void requireUnchangedForRuns(TableRow t, VersionRow v, EffectivePeriod proposed, String what) {
        List<RunUsage> usages = usageStore.lookupUsages(t.id(), v.id()).stream().map(VersionUsage::usage).toList();
        List<RunUsage> broken = ApprovedRunGuard.broken(v.period(), proposed, usages);
        if (broken.isEmpty()) {
            return;
        }
        String runs = broken.stream().map(u -> u.runNo() + " (" + u.status() + ")").collect(Collectors.joining(", "));
        throw new ApiException(HttpStatus.CONFLICT, "version-used-by-approved-run", "Version " + v.versionNo()
                + " of lookup table " + t.def().code() + " cannot be " + what + ": submitted or approved payroll"
                + " run(s) used it: " + runs + ". Publish a new version starting after the periods of those runs",
                Map.of("runs", broken.stream().map(LookupTableService::usageView).toList()));
    }

    private Map<UUID, List<RunUsageView>> usages(UUID tableId, UUID versionId) {
        return usageStore.lookupUsages(tableId, versionId).stream().collect(Collectors.groupingBy(
                VersionUsage::versionId, Collectors.mapping(u -> usageView(u.usage()), Collectors.toList())));
    }

    private List<VersionRow> published(UUID tableId) {
        return store.versions(tableId).stream().filter(v -> "PUBLISHED".equals(v.status())).toList();
    }

    private static Dated dated(VersionRow v) {
        return new Dated(v.id(), v.period());
    }

    private TableRow load(UUID id) {
        return store.table(id).orElseThrow(() -> ApiException.notFound("Lookup table", id));
    }

    private TableRow lock(UUID id) {
        return store.lockTable(id).orElseThrow(() -> ApiException.notFound("Lookup table", id));
    }

    private VersionRow loadVersion(UUID tableId, UUID versionId) {
        return store.version(tableId, versionId)
                .orElseThrow(() -> ApiException.notFound("Lookup table version", versionId));
    }

    private static void requireDraft(VersionRow v, String what) {
        if (!"DRAFT".equals(v.status())) {
            throw ApiException.conflict("version-not-draft", "Only a DRAFT version can be " + what
                    + "; this one is " + v.status() + ". Create a new version instead");
        }
    }

    private static ApiException stale(String what) {
        return ApiException.conflict("stale-version", "The " + what + " was changed by someone else; reload it");
    }

    static RunUsageView usageView(RunUsage u) {
        return new RunUsageView(u.runId(), u.runNo(), u.status(), u.period().validFrom(), u.period().validTo());
    }

    static TableView view(TableRow t) {
        LookupTableDef d = t.def();
        return new TableView(t.id(), d.code(), d.nameVi(), d.nameEn(), d.kind().name(),
                d.keyTypes().stream().map(Enum::name).toList(), d.valueType().name(), d.referenceKind(), t.status(),
                t.version());
    }

    static VersionView view(VersionRow v, List<LookupRow> rows, List<RunUsageView> usedBy) {
        return new VersionView(v.id(), v.tableId(), v.versionNo(), v.period().validFrom(), v.period().validTo(),
                v.status(), v.rowCount(), v.rowsSha256(), v.publishedAt(), v.publishedBy(), v.version(),
                rows == null ? null : rows.stream().map(LookupTableService::view).toList(), usedBy);
    }

    static RowView view(LookupRow r) {
        Band b = r.band();
        return b == null ? new RowView(r.rowNo(), r.keys(), r.value(), null, null, null, null)
                : new RowView(r.rowNo(), null, null, b.from(), b.to(), b.rate(), b.fixed());
    }
}
