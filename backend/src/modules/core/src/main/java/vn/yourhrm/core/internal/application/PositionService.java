package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.PositionChanged;
import vn.yourhrm.core.api.PositionHolders;
import vn.yourhrm.core.api.PositionHolders.Holder;
import vn.yourhrm.core.api.Positions;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.core.internal.infra.EffectiveDatedVersions;
import vn.yourhrm.core.internal.infra.EffectiveDatedVersions.Removal;
import vn.yourhrm.core.internal.infra.EffectiveDatedVersions.Slot;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Positions as budgeted seats (BR-CORE-022, P-03; Dev1 core-p2): code, job title, org unit (its legal entity is
 * denormalised for scope filters), location, grade range, reports-to position, FTE budget, cost centre, status
 * PROPOSED / ACTIVE / FROZEN / CLOSED, critical flag; effective-dated (anchor {@code core.position} + pattern A
 * {@code core.position_version}). Position control (BR-CORE-023, {@code core.position_control}) and the occupancy
 * (BR-CORE-024: budget, filled from People's {@link PositionHolders}, vacant, in recruitment from the
 * {@code core.ext_rec_requisition} projection) are computed here.
 *
 * <p>Reads are scoped by {@code core.position.view} on the position's legal entity / org unit / location; writes need
 * {@code core.position.create} / {@code .update} on the org unit (and on the target unit of a move).
 */
@Service
public class PositionService implements Positions {

    private static final ScopePredicate.Columns SCOPE_COLUMNS =
            new ScopePredicate.Columns("v.legal_entity_id", "v.org_unit_id", "v.location_id", null);
    public static final Set<String> STATUSES = Set.of("PROPOSED", "ACTIVE", "FROZEN", "CLOSED");
    private static final BigDecimal MAX_FTE = new BigDecimal("9999.99");

    private final JdbcClient jdbc;
    private final AuthorizationService authz;
    private final EffectiveDatedVersions versions;
    private final ObjectProvider<PositionHolders> holders;
    private final ObjectProvider<Settings> settings;
    private final ApplicationEventPublisher events;
    private final AuditLog audit;
    private final BusinessClock clock;

    public PositionService(JdbcClient jdbc, AuthorizationService authz, EffectiveDatedVersions versions,
            ObjectProvider<PositionHolders> holders, ObjectProvider<Settings> settings,
            ApplicationEventPublisher events, AuditLog audit, BusinessClock clock) {
        this.jdbc = jdbc;
        this.authz = authz;
        this.versions = versions;
        this.holders = holders;
        this.settings = settings;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    static final EffectiveDatedVersions.Table POSITION = new EffectiveDatedVersions.Table("core.position",
            "core.position_version", "position_id");

    /** The full attribute set of one version (PUT semantics). */
    public record Attributes(String titleOverride, UUID jobTitleId, UUID orgUnitId, UUID locationId, UUID costCentreId,
            UUID reportsToPositionId, UUID gradeMinId, UUID gradeMaxId, BigDecimal fteBudget, String status,
            Boolean critical) {
    }

    /** One version plus display names (as of the requested date, or of the version's start for the history). */
    public record PositionView(UUID id, String code, UUID versionId, LocalDate validFrom, LocalDate validTo,
            String title, String titleOverride, UUID jobTitleId, String jobTitleCode, String jobTitleName,
            UUID orgUnitId, String orgUnitCode, String orgUnitName, UUID legalEntityId, String legalEntityCode,
            UUID locationId, String locationCode, UUID costCentreId, String costCentreCode,
            UUID reportsToPositionId, String reportsToCode, UUID gradeMinId, String gradeMinCode, UUID gradeMaxId,
            String gradeMaxCode, BigDecimal fteBudget, String status, boolean critical, UUID reorgPackageId,
            int version) {

        public Attributes attributes() {
            return new Attributes(titleOverride, jobTitleId, orgUnitId, locationId, costCentreId, reportsToPositionId,
                    gradeMinId, gradeMaxId, fteBudget, status, critical);
        }
    }

    /**
     * BR-CORE-024: one position's occupancy on a date. {@code vacantFte} = budget − filled (never below 0);
     * {@code inRecruitment} = open vacancies of live requisitions for the seat; {@code overFilled} when filled
     * exceeds the budget.
     */
    public record Occupancy(UUID positionId, String code, String title, UUID orgUnitId, String orgUnitName,
            String status, boolean critical, BigDecimal fteBudget, BigDecimal filledFte, BigDecimal vacantFte,
            int holderCount, int inRecruitment, boolean overFilled, List<Holder> holders) {
    }

    /** Totals of an occupancy report. */
    public record OccupancyReport(LocalDate asOf, BigDecimal fteBudget, BigDecimal filledFte, BigDecimal vacantFte,
            int inRecruitment, int positions, int vacantPositions, List<Occupancy> rows) {
    }

    // ------------------------------------------------------------------------------------------------ reads

    /** Positions in effect on {@code asOf} in the caller's scope; optional unit (± subtree), legal entity, status. */
    @Transactional(readOnly = true)
    public List<PositionView> list(LocalDate asOf, UUID orgUnitId, boolean includeSubtree, UUID legalEntityId,
            String status, String query) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        UUID tenant = TenantContext.current().tenantId();
        String unitPath = null;
        if (orgUnitId != null && includeSubtree) {
            unitPath = jdbc.sql("""
                            select cast(path as text) from core.org_unit_version
                             where tenant_id = :t and org_unit_id = :id and valid_during @> cast(:d as date)""")
                    .param("t", tenant).param("id", orgUnitId).param("d", date).query(String.class).optional()
                    .orElse(null);
        }
        String q = query == null || query.isBlank() ? null : "%" + query.trim().toLowerCase() + "%";
        SqlFragment scope = authz.scopeFor(CorePermissions.POSITION_VIEW, date).toSql(SCOPE_COLUMNS, "s");
        return jdbc.sql(SELECT + """
                         where v.tenant_id = :t and v.valid_during @> cast(:d as date)
                           and (cast(:ou as uuid) is null or v.org_unit_id = :ou or (cast(:path as text) is not null
                                and exists (select 1 from core.org_unit_version ouv where ouv.tenant_id = v.tenant_id
                                             and ouv.org_unit_id = v.org_unit_id and ouv.valid_during @> cast(:d as date)
                                             and ouv.path <@ cast(:path as ltree))))
                           and (cast(:le as uuid) is null or v.legal_entity_id = :le)
                           and (cast(:status as text) is null or v.status = :status)
                           and (cast(:q as text) is null or lower(p.code) like :q
                                or lower(coalesce(v.title_override, jt.name_vi)) like :q)
                           and\s""" + scope.sql() + " order by p.code")
                .param("t", tenant).param("d", date).param("nd", date).param("ou", orgUnitId).param("path", unitPath)
                .param("le", legalEntityId).param("status", status).param("q", q).params(scope.params())
                .query((rs, n) -> map(rs)).list();
    }

    @Transactional(readOnly = true)
    public PositionView get(UUID id, LocalDate asOf) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        PositionView v = findView(id, date).orElseThrow(() -> notInEffect(id, date));
        assertCan(CorePermissions.POSITION_VIEW, v.orgUnitId(), date, id);
        return v;
    }

    @Transactional(readOnly = true)
    public List<PositionView> history(UUID id) {
        List<PositionView> history = jdbc.sql(SELECT + " where v.tenant_id = :t and v.position_id = :id order by v.valid_from")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("nd", null)
                .query((rs, n) -> map(rs)).list();
        if (history.isEmpty()) {
            throw ApiException.notFound("Position", id);
        }
        PositionView last = history.getLast();
        assertCan(CorePermissions.POSITION_VIEW, last.orgUnitId(), last.validFrom(), id);
        return history;
    }

    /** Holders of one position on {@code asOf} (People's data, through the SPI). */
    @Transactional(readOnly = true)
    public List<Holder> holdersOf(UUID id, LocalDate asOf) {
        PositionView v = get(id, asOf);
        return holderMap(List.of(v.id()), asOf == null ? clock.today() : asOf).getOrDefault(v.id(), List.of());
    }

    /**
     * BR-CORE-024 occupancy as of {@code asOf}: per position in scope (optionally one unit with its subtree, or one
     * legal entity) the budget, filled FTE, vacant FTE and the vacancies in recruitment, plus totals.
     */
    @Transactional(readOnly = true)
    public OccupancyReport occupancy(LocalDate asOf, UUID orgUnitId, UUID legalEntityId, boolean includeHolders) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        List<PositionView> positions = list(date, orgUnitId, true, legalEntityId, null, null).stream()
                .filter(p -> !"CLOSED".equals(p.status())).toList();
        Map<UUID, List<Holder>> held = holderMap(positions.stream().map(PositionView::id).toList(), date);
        Map<UUID, Integer> recruiting = recruiting(positions.stream().map(PositionView::id).toList());
        List<Occupancy> rows = new ArrayList<>();
        BigDecimal budget = BigDecimal.ZERO;
        BigDecimal filled = BigDecimal.ZERO;
        BigDecimal vacant = BigDecimal.ZERO;
        int inRec = 0;
        int vacantPositions = 0;
        for (PositionView p : positions) {
            List<Holder> h = held.getOrDefault(p.id(), List.of());
            BigDecimal f = sumFte(h);
            BigDecimal v = p.fteBudget().subtract(f).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
            int r = recruiting.getOrDefault(p.id(), 0);
            rows.add(new Occupancy(p.id(), p.code(), p.title(), p.orgUnitId(), p.orgUnitName(), p.status(),
                    p.critical(), p.fteBudget(), f, v, h.size(), r, f.compareTo(p.fteBudget()) > 0,
                    includeHolders ? h : List.of()));
            budget = budget.add(p.fteBudget());
            filled = filled.add(f);
            vacant = vacant.add(v);
            inRec += r;
            if (v.signum() > 0) {
                vacantPositions++;
            }
        }
        return new OccupancyReport(date, budget, filled, vacant, inRec, rows.size(), vacantPositions, rows);
    }

    // ------------------------------------------------------------------------------------------------ writes

    @Transactional
    public PositionView create(String code, LocalDate validFrom, Attributes a) {
        TenantContext ctx = TenantContext.current();
        UUID tenant = ctx.tenantId();
        LocalDate from = validFrom == null ? clock.today() : validFrom;
        Objects.requireNonNull(a.orgUnitId(), "orgUnitId");
        if (!authz.can(CorePermissions.POSITION_CREATE, new AuthorizationTarget.OrgUnit(a.orgUnitId()), from)) {
            throw ApiException.notFound("Org unit", a.orgUnitId());
        }
        if (jdbc.sql("select exists (select 1 from core.position where tenant_id = :t and code = :c)")
                .param("t", tenant).param("c", code).query(Boolean.class).single()) {
            throw ApiException.conflict("position-code-taken", "A position with code " + code + " already exists");
        }
        UUID id = Ids.newId();
        String status = a.status() == null ? "ACTIVE" : a.status();
        Attributes attrs = withStatus(a, status);
        UUID le = validate(tenant, id, from, attrs);
        jdbc.sql("insert into core.position (tenant_id, id, code, created_by, updated_by) values (:t, :id, :c, :u, :u)")
                .param("t", tenant).param("id", id).param("c", code).param("u", ctx.userAccountId()).update();
        insertVersion(tenant, id, from, null, attrs, le, null);
        PositionView created = findView(id, from).orElseThrow();
        publish(created, "CREATED", from);
        return created;
    }

    /**
     * Applies {@code a} from {@code effectiveFrom}: corrects the version starting then or splits the covering one
     * (later versions stay). Closing needs the seat empty (P-03 step 5: "đóng vị trí đang có người đảm nhiệm → chặn").
     */
    @Transactional
    public PositionView changeFrom(UUID id, LocalDate effectiveFrom, Attributes a, Integer expectedVersion) {
        UUID tenant = TenantContext.current().tenantId();
        PositionView before = findView(id, effectiveFrom).orElseThrow(() -> notInEffect(id, effectiveFrom));
        assertCan(CorePermissions.POSITION_UPDATE, before.orgUnitId(), effectiveFrom, id);
        if (a.orgUnitId() != null && !a.orgUnitId().equals(before.orgUnitId())
                && !authz.can(CorePermissions.POSITION_UPDATE, new AuthorizationTarget.OrgUnit(a.orgUnitId()), effectiveFrom)) {
            throw ApiException.notFound("Org unit", a.orgUnitId());
        }
        versions.checkAndBump(POSITION, tenant, id, expectedVersion, TenantContext.current().userAccountId(),
                "Position " + before.code());
        Attributes attrs = withStatus(a, a.status() == null ? before.status() : a.status());
        PositionView after = apply(tenant, id, effectiveFrom, attrs, before, null);
        publish(after, Objects.equals(before.status(), attrs.status()) ? "CHANGED" : "STATUS_CHANGED", effectiveFrom);
        return after;
    }

    /** Status only (freeze, reactivate, close, activate a proposal) from {@code effectiveFrom}. */
    @Transactional
    public PositionView changeStatus(UUID id, LocalDate effectiveFrom, String status, Integer expectedVersion) {
        PositionView before = findView(id, effectiveFrom).orElseThrow(() -> notInEffect(id, effectiveFrom));
        return changeFrom(id, effectiveFrom, withStatus(before.attributes(), status), expectedVersion);
    }

    /** Removes a planned (not yet effective) version; the previous one is extended over the freed period. */
    @Transactional
    public PositionView removePlannedVersion(UUID id, UUID versionId, int expectedVersion) {
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        PositionView current = findView(id, today).orElseThrow(() -> notInEffect(id, today));
        assertCan(CorePermissions.POSITION_UPDATE, current.orgUnitId(), today, id);
        versions.checkAndBump(POSITION, tenant, id, expectedVersion, TenantContext.current().userAccountId(),
                "Position " + current.code());
        Removal removal = versions.removePlanned(POSITION, tenant, id, versionId, today);
        PositionView extended = findView(id, removal.removed().validFrom()).orElseThrow();
        audit.record(new BusinessAction("REMOVE_PLANNED_VERSION", "core", "position", id, extended.legalEntityId(),
                Map.of("versionId", versionId.toString(), "validFrom", removal.removed().validFrom().toString())));
        publish(extended, "VERSION_REMOVED", removal.removed().validFrom());
        return extended;
    }

    // ------------------------------------------------------------------------------------------------ reorg (system)

    /** BR-CORE-014: moves a position to {@code toOrgUnitId} from {@code from} for a reorg package (no user check). */
    void moveForReorg(UUID id, UUID toOrgUnitId, LocalDate from, UUID packageId) {
        UUID tenant = TenantContext.current().tenantId();
        PositionView before = findView(id, from).orElseThrow(() -> notInEffect(id, from));
        versions.checkAndBump(POSITION, tenant, id, null, TenantContext.current().userAccountId(), "Position " + before.code());
        Attributes a = before.attributes();
        Attributes moved;
        // the location / cost centre may belong to another legal entity after the move: keep them when still valid
        UUID targetLe = unitLegalEntity(tenant, toOrgUnitId, from).orElseThrow(() -> ApiException.unprocessable(
                "invalid-org-unit", "Target org unit " + toOrgUnitId + " is not active on " + from));
        if (targetLe.equals(before.legalEntityId())) {
            moved = new Attributes(a.titleOverride(), a.jobTitleId(), toOrgUnitId, a.locationId(), a.costCentreId(),
                    a.reportsToPositionId(), a.gradeMinId(), a.gradeMaxId(), a.fteBudget(), a.status(), a.critical());
        } else {
            moved = new Attributes(a.titleOverride(), a.jobTitleId(), toOrgUnitId, null, null, a.reportsToPositionId(),
                    a.gradeMinId(), a.gradeMaxId(), a.fteBudget(), a.status(), a.critical());
        }
        PositionView after = apply(tenant, id, from, moved, before, packageId);
        publish(after, "MOVED_BY_REORG", from);
    }

    /** BR-CORE-014: closes an empty position of a dissolved unit from {@code from} for a reorg package. */
    void closeForReorg(UUID id, LocalDate from, UUID packageId) {
        UUID tenant = TenantContext.current().tenantId();
        PositionView before = findView(id, from).orElseThrow(() -> notInEffect(id, from));
        if ("CLOSED".equals(before.status())) {
            return;
        }
        versions.checkAndBump(POSITION, tenant, id, null, TenantContext.current().userAccountId(), "Position " + before.code());
        PositionView after = apply(tenant, id, from, withStatus(before.attributes(), "CLOSED"), before, packageId);
        publish(after, "CLOSED_BY_REORG", from);
    }

    /** Open positions (not CLOSED) of an org unit on a date, without a permission check (reorg analysis). */
    List<PositionView> openPositionsOf(UUID orgUnitId, LocalDate date) {
        return jdbc.sql(SELECT + " where v.tenant_id = :t and v.org_unit_id = :ou and v.valid_during @> cast(:d as date)"
                        + " and v.status <> 'CLOSED' order by p.code")
                .param("t", TenantContext.current().tenantId()).param("ou", orgUnitId).param("d", date)
                .param("nd", date).query((rs, n) -> map(rs)).list();
    }

    Optional<PositionView> findAt(UUID id, LocalDate date) {
        return findView(id, date);
    }

    // ------------------------------------------------------------------------------------------------ Positions API

    /** Overrides the interface default, which would call {@link #find(Collection, LocalDate)} outside a transaction. */
    @Override
    @Transactional(readOnly = true)
    public Optional<PositionInfo> find(UUID positionId, LocalDate asOf) {
        return find(List.of(positionId), asOf).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PositionInfo> find(Collection<UUID> positionIds, LocalDate asOf) {
        if (positionIds.isEmpty()) {
            return List.of();
        }
        LocalDate date = asOf == null ? clock.today() : asOf;
        return jdbc.sql(SELECT + " where v.tenant_id = :t and v.position_id in (:ids) and v.valid_during @> cast(:d as date)"
                        + " order by p.code")
                .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(new HashSet<>(positionIds)))
                .param("d", date).param("nd", date).query((rs, n) -> map(rs)).list().stream()
                .map(PositionService::info).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PositionInfo> inOrgUnit(UUID orgUnitId, LocalDate asOf) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        return jdbc.sql(SELECT + " where v.tenant_id = :t and v.org_unit_id = :ou and v.valid_during @> cast(:d as date)"
                        + " order by p.code")
                .param("t", TenantContext.current().tenantId()).param("ou", orgUnitId)
                .param("d", date).param("nd", date).query((rs, n) -> map(rs)).list().stream()
                .map(PositionService::info).toList();
    }

    private static PositionInfo info(PositionView v) {
        return new PositionInfo(v.id(), v.code(), v.title(), v.jobTitleId(), v.orgUnitId(), v.legalEntityId(),
                v.locationId(), v.costCentreId(), v.reportsToPositionId(), v.gradeMinId(), v.gradeMaxId(),
                v.fteBudget(), v.status(), v.critical(), v.validFrom(), v.validTo());
    }

    @Override
    @Transactional(readOnly = true)
    public ControlResult checkAssignment(UUID legalEntityId, UUID positionId, BigDecimal fte, LocalDate from,
            UUID excludingEmploymentId) {
        LocalDate date = from == null ? clock.today() : from;
        String mode = controlMode(legalEntityId, date);
        BigDecimal wanted = fte == null ? BigDecimal.ONE : fte;
        PositionView v = positionId == null ? null : findView(positionId, date).orElse(null);
        BigDecimal filled = null;
        if (v != null && !"OFF".equals(mode)) {
            filled = sumFte(holderMap(List.of(positionId), date).getOrDefault(positionId, List.of()).stream()
                    .filter(x -> !Objects.equals(x.employmentId(), excludingEmploymentId)).toList());
        }
        Seat seat = v == null ? null : new Seat(v.legalEntityId(), v.status(), v.fteBudget());
        return decide(mode, legalEntityId, positionId, seat, filled, wanted, date,
                v == null ? null : v.orgUnitId());
    }

    /** What {@link #decide} needs of a position version. */
    record Seat(UUID legalEntityId, String status, BigDecimal fteBudget) {
    }

    /**
     * The pure position-control rule (CORE-P2-38, unit-tested). {@code seat} null with a {@code positionId} = unknown
     * position; {@code filledByOthers} null = holders not looked up (OFF mode).
     */
    static ControlResult decide(String mode, UUID legalEntityId, UUID positionId, Seat seat, BigDecimal filledByOthers,
            BigDecimal wanted, LocalDate asOf, UUID positionOrgUnitId) {
        String control = "STRICT".equals(mode) ? "BLOCK" : "SOFT".equals(mode) ? "WARN" : null;
        List<String> integrity = new ArrayList<>();
        List<String> controls = new ArrayList<>();
        BigDecimal remaining = null;
        if (positionId == null) {
            if ("STRICT".equals(mode)) {
                controls.add(POSITION_REQUIRED);
            }
        } else if (seat == null) {
            integrity.add(UNKNOWN_POSITION);
        } else {
            if (legalEntityId != null && !legalEntityId.equals(seat.legalEntityId())) {
                integrity.add(POSITION_OTHER_LEGAL_ENTITY);
            }
            if ("CLOSED".equals(seat.status())) {
                integrity.add(POSITION_CLOSED);
            } else if ("FROZEN".equals(seat.status())) {
                controls.add(POSITION_FROZEN);
            } else if (!"ACTIVE".equals(seat.status())) {
                controls.add(POSITION_NOT_ACTIVE);
            }
            if (filledByOthers != null) {
                BigDecimal left = seat.fteBudget().subtract(filledByOthers).setScale(2, RoundingMode.HALF_UP);
                if (left.compareTo(wanted) < 0) {
                    controls.add(POSITION_FULL);
                }
                remaining = left.max(BigDecimal.ZERO);
            }
        }
        List<String> reasons = new ArrayList<>(integrity);
        if (control != null) {
            reasons.addAll(controls);
        }
        String decision = !integrity.isEmpty() ? "BLOCK" : reasons.isEmpty() ? "OK" : control;
        return new ControlResult(mode, decision, List.copyOf(reasons), seat == null ? null : seat.fteBudget(),
                filledByOthers, remaining, wanted, asOf, positionId, positionOrgUnitId,
                seat == null ? null : seat.legalEntityId(), seat == null ? null : seat.status());
    }

    /** The effective {@code core.position_control} of a legal entity on a date (OFF when settings are unavailable). */
    String controlMode(UUID legalEntityId, LocalDate date) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return "OFF";
        }
        try {
            return s.stringValue(PositionCatalogues.POSITION_CONTROL, new Settings.Scope(legalEntityId, null), date);
        } catch (ApiException ex) {
            return "OFF";
        }
    }

    // ------------------------------------------------------------------------------------------------ internals

    private PositionView apply(UUID tenant, UUID id, LocalDate from, Attributes a, PositionView before, UUID packageId) {
        Slot slot = versions.slotFor(POSITION, tenant, id, from);
        UUID le = validate(tenant, id, from, a);
        if ("CLOSED".equals(a.status()) && !"CLOSED".equals(before.status())) {
            List<Holder> h = holderMap(List.of(id), from).getOrDefault(id, List.of());
            if (!h.isEmpty()) {
                throw ApiException.conflict("position-occupied", "Position " + before.code() + " still has "
                        + h.size() + " holder(s) on " + from + "; move them first");
            }
            if (slot.covering().validTo() != null) {
                throw ApiException.conflict("future-versions-exist", "Position " + before.code()
                        + " has changes planned from " + slot.covering().validTo() + "; close it after them");
            }
        }
        if ("STRICT".equals(controlMode(le, from)) && a.fteBudget() != null
                && a.fteBudget().compareTo(before.fteBudget()) < 0) {
            BigDecimal filled = sumFte(holderMap(List.of(id), from).getOrDefault(id, List.of()));
            if (a.fteBudget().compareTo(filled) < 0) {
                throw ApiException.unprocessable("fte-below-filled", "The FTE budget " + a.fteBudget()
                        + " is below the filled FTE " + filled + " (position control STRICT)");
            }
        }
        if (slot.split()) {
            versions.closeAt(POSITION, tenant, slot.covering().id(), from);
            insertVersion(tenant, id, from, slot.covering().validTo(), a, le, packageId);
        } else {
            Map<String, Object> p = params(tenant, a, le);
            p.put("vid", slot.covering().id());
            p.put("pkg", packageId);
            jdbc.sql("""
                            update core.position_version
                               set title_override = :title, job_title_id = :jt, org_unit_id = :ou, legal_entity_id = :le,
                                   location_id = :loc, cost_centre_id = :cc, reports_to_position_id = :rep,
                                   grade_min_id = :gmin, grade_max_id = :gmax, fte_budget = :fte, status = :status,
                                   is_critical = :critical,
                                   reorg_package_id = coalesce(cast(:pkg as uuid), reorg_package_id),
                                   updated_by = :actor, version = version + 1
                             where tenant_id = :t and id = :vid""")
                    .params(p).update();
        }
        return findView(id, from).orElseThrow();
    }

    /** Validates the attributes on {@code from}; returns the legal entity of the org unit. */
    private UUID validate(UUID tenant, UUID id, LocalDate from, Attributes a) {
        if (a.jobTitleId() == null || a.orgUnitId() == null) {
            throw ApiException.unprocessable("missing-attributes", "Job title and org unit are required");
        }
        if (!STATUSES.contains(a.status())) {
            throw ApiException.unprocessable("invalid-status", "Status must be one of " + STATUSES);
        }
        BigDecimal fte = a.fteBudget() == null ? BigDecimal.ONE : a.fteBudget();
        if (fte.signum() < 0 || fte.compareTo(MAX_FTE) > 0 || fte.stripTrailingZeros().scale() > 2) {
            throw ApiException.unprocessable("invalid-fte", "The FTE budget must be between 0 and 9999.99 (2 decimals)");
        }
        Map<String, Object> w = new HashMap<>();
        w.put("t", tenant);
        w.put("id", id);
        w.put("from", from);
        if (!exists("select 1 from core.job_title where tenant_id = :t and id = :jt and is_active", with(w, "jt", a.jobTitleId()))) {
            throw ApiException.unprocessable("unknown-job-title", "Job title " + a.jobTitleId() + " does not exist or is inactive");
        }
        UUID le = unitLegalEntity(tenant, a.orgUnitId(), from).orElseThrow(() -> ApiException.unprocessable(
                "invalid-org-unit", "Org unit " + a.orgUnitId() + " is not active on " + from));
        w.put("le", le);
        if (a.locationId() != null && !exists("""
                        select 1 from core.location where tenant_id = :t and id = :loc and legal_entity_id = :le
                           and (status = 'ACTIVE' or closed_from > :from)""", with(w, "loc", a.locationId()))) {
            throw ApiException.unprocessable("invalid-location",
                    "Location " + a.locationId() + " is not an active location of the unit's legal entity");
        }
        if (a.costCentreId() != null && !exists("""
                        select 1 from core.cost_centre where tenant_id = :t and id = :cc and legal_entity_id = :le
                           and valid_from <= :from and (valid_to is null or valid_to > :from)""",
                with(w, "cc", a.costCentreId()))) {
            throw ApiException.unprocessable("invalid-cost-centre",
                    "Cost centre " + a.costCentreId() + " is not valid for the unit's legal entity on " + from);
        }
        validateGrades(w, a);
        if (a.reportsToPositionId() != null) {
            if (a.reportsToPositionId().equals(id)) {
                throw ApiException.unprocessable("position-cycle", "A position cannot report to itself");
            }
            if (!exists("""
                            select 1 from core.position_version where tenant_id = :t and position_id = :rep
                               and status <> 'CLOSED' and valid_during @> cast(:from as date)""",
                    with(w, "rep", a.reportsToPositionId()))) {
                throw ApiException.unprocessable("invalid-reports-to",
                        "Reports-to position " + a.reportsToPositionId() + " is not open on " + from);
            }
            // no cycle: walk up the reports-to chain as of the date
            if (exists("""
                            with recursive chain(pid, depth) as (
                              select cast(:rep as uuid), 1
                              union all
                              select v.reports_to_position_id, c.depth + 1 from chain c
                                join core.position_version v on v.tenant_id = :t and v.position_id = c.pid
                                 and v.valid_during @> cast(:from as date)
                               where v.reports_to_position_id is not null and c.depth < 100)
                            select 1 from chain where pid = :id""", w)) {
                throw ApiException.unprocessable("position-cycle",
                        "The reports-to position reports (indirectly) to this position; that would create a cycle");
            }
        }
        return le;
    }

    private void validateGrades(Map<String, Object> w, Attributes a) {
        record G(UUID structure, int rank) {
        }
        Map<UUID, G> grades = new LinkedHashMap<>();
        for (UUID g : new UUID[] {a.gradeMinId(), a.gradeMaxId()}) {
            if (g == null) {
                continue;
            }
            Optional<G> found = jdbc.sql("""
                            select grade_structure_id, rank_order from core.grade
                             where tenant_id = :t and id = :g and is_active and valid_during @> cast(:from as date)""")
                    .param("t", w.get("t")).param("g", g).param("from", w.get("from"))
                    .query((rs, n) -> new G(rs.getObject(1, UUID.class), rs.getInt(2))).optional();
            grades.put(g, found.orElseThrow(() -> ApiException.unprocessable("invalid-grade",
                    "Grade " + g + " does not exist or is not in effect on " + w.get("from"))));
        }
        if (a.gradeMinId() != null && a.gradeMaxId() != null) {
            G min = grades.get(a.gradeMinId());
            G max = grades.get(a.gradeMaxId());
            if (!min.structure().equals(max.structure()) || min.rank() > max.rank()) {
                throw ApiException.unprocessable("invalid-grade-range",
                        "The minimum and maximum grades must belong to one structure, minimum first");
            }
        }
    }

    private Optional<UUID> unitLegalEntity(UUID tenant, UUID orgUnitId, LocalDate date) {
        return jdbc.sql("""
                        select legal_entity_id from core.org_unit_version
                         where tenant_id = :t and org_unit_id = :ou and status = 'ACTIVE'
                           and valid_during @> cast(:d as date)""")
                .param("t", tenant).param("ou", orgUnitId).param("d", date).query(UUID.class).optional();
    }

    private void insertVersion(UUID tenant, UUID id, LocalDate from, LocalDate to, Attributes a, UUID le, UUID packageId) {
        Map<String, Object> p = params(tenant, a, le);
        p.put("vid", Ids.newId());
        p.put("id", id);
        p.put("from", from);
        p.put("to", to);
        p.put("pkg", packageId);
        jdbc.sql("""
                        insert into core.position_version (tenant_id, id, position_id, valid_from, valid_to,
                               title_override, job_title_id, org_unit_id, legal_entity_id, location_id, cost_centre_id,
                               reports_to_position_id, grade_min_id, grade_max_id, fte_budget, status, is_critical,
                               reorg_package_id, created_by, updated_by)
                        values (:t, :vid, :id, :from, :to, :title, :jt, :ou, :le, :loc, :cc, :rep, :gmin, :gmax, :fte,
                                :status, :critical, :pkg, :actor, :actor)""")
                .params(p).update();
    }

    private static Map<String, Object> params(UUID tenant, Attributes a, UUID le) {
        Map<String, Object> p = new HashMap<>();
        p.put("t", tenant);
        p.put("title", a.titleOverride() == null || a.titleOverride().isBlank() ? null : a.titleOverride().trim());
        p.put("jt", a.jobTitleId());
        p.put("ou", a.orgUnitId());
        p.put("le", le);
        p.put("loc", a.locationId());
        p.put("cc", a.costCentreId());
        p.put("rep", a.reportsToPositionId());
        p.put("gmin", a.gradeMinId());
        p.put("gmax", a.gradeMaxId());
        p.put("fte", a.fteBudget() == null ? BigDecimal.ONE : a.fteBudget());
        p.put("status", a.status());
        p.put("critical", Boolean.TRUE.equals(a.critical()));
        p.put("actor", TenantContext.current().userAccountId());
        return p;
    }

    private static Attributes withStatus(Attributes a, String status) {
        return new Attributes(a.titleOverride(), a.jobTitleId(), a.orgUnitId(), a.locationId(), a.costCentreId(),
                a.reportsToPositionId(), a.gradeMinId(), a.gradeMaxId(), a.fteBudget(), status, a.critical());
    }

    private void publish(PositionView v, String change, LocalDate from) {
        if (ReorgSimulation.active()) {
            return;
        }
        events.publishEvent(new PositionChanged(TenantContext.current().tenantId(), v.id(), v.code(), change, from,
                v.legalEntityId(), v.orgUnitId(), v.jobTitleId(), v.status(), v.fteBudget(), v.reorgPackageId()));
    }

    Map<UUID, List<Holder>> holderMap(List<UUID> positionIds, LocalDate date) {
        if (positionIds.isEmpty()) {
            return Map.of();
        }
        return holders.getIfAvailable(() -> PositionHolders.NONE).holders(positionIds, date);
    }

    /** Open vacancies of live requisitions per position (C-17 projection). */
    Map<UUID, Integer> recruiting(List<UUID> positionIds) {
        if (positionIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> out = new HashMap<>();
        jdbc.sql("""
                        select position_id, sum(open_vacancies) from core.ext_rec_requisition
                         where tenant_id = :t and position_id in (:ids) and status in ('APPROVED', 'ON_HOLD')
                         group by position_id""")
                .param("t", TenantContext.current().tenantId()).param("ids", positionIds)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        return out;
    }

    static BigDecimal sumFte(List<Holder> holders) {
        return holders.stream().map(h -> h.fte() == null ? BigDecimal.ONE : h.fte())
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static Map<String, Object> with(Map<String, Object> params, String key, Object value) {
        params.put(key, value);
        return params;
    }

    private boolean exists(String sql, Map<String, Object> params) {
        return jdbc.sql("select exists (" + sql + ")").params(params).query(Boolean.class).single();
    }

    private void assertCan(String permission, UUID orgUnitId, LocalDate date, UUID positionId) {
        if (!authz.can(permission, new AuthorizationTarget.OrgUnit(orgUnitId), date)) {
            throw ApiException.notFound("Position", positionId); // no existence oracle across scopes
        }
    }

    private static ApiException notInEffect(UUID id, LocalDate date) {
        return ApiException.unprocessable("no-version-at-date", "Position " + id + " is not in effect on " + date);
    }

    private Optional<PositionView> findView(UUID id, LocalDate date) {
        return jdbc.sql(SELECT + " where v.tenant_id = :t and v.position_id = :id and v.valid_during @> cast(:d as date)")
                .param("t", TenantContext.current().tenantId()).param("id", id).param("d", date).param("nd", date)
                .query((rs, n) -> map(rs)).optional();
    }

    /** {@code :nd} = the date referenced names are taken at (null = the version's own start). */
    private static final String SELECT = """
            select p.code as pos_code, p.version as pos_version, jt.code as jt_code, jt.name_vi as jt_name,
                   le.code as le_code, loc.code as loc_code, cc.code as cc_code, rp.code as rep_code,
                   gmin.code as gmin_code, gmax.code as gmax_code, u.code as ou_code, ouv.name_vi as ou_name, v.*
              from core.position_version v
              join core.position p on p.tenant_id = v.tenant_id and p.id = v.position_id
              join core.job_title jt on jt.tenant_id = v.tenant_id and jt.id = v.job_title_id
              join core.legal_entity le on le.tenant_id = v.tenant_id and le.id = v.legal_entity_id
              join core.org_unit u on u.tenant_id = v.tenant_id and u.id = v.org_unit_id
              left join lateral (
                    select x.name_vi from core.org_unit_version x
                     where x.tenant_id = v.tenant_id and x.org_unit_id = v.org_unit_id
                     order by (x.valid_during @> coalesce(cast(:nd as date), v.valid_from)) desc, x.valid_from desc
                     limit 1) ouv on true
              left join core.location loc on loc.tenant_id = v.tenant_id and loc.id = v.location_id
              left join core.cost_centre cc on cc.tenant_id = v.tenant_id and cc.id = v.cost_centre_id
              left join core.position rp on rp.tenant_id = v.tenant_id and rp.id = v.reports_to_position_id
              left join core.grade gmin on gmin.tenant_id = v.tenant_id and gmin.id = v.grade_min_id
              left join core.grade gmax on gmax.tenant_id = v.tenant_id and gmax.id = v.grade_max_id
            """;

    private static PositionView map(ResultSet rs) throws SQLException {
        String override = rs.getString("title_override");
        return new PositionView(rs.getObject("position_id", UUID.class), rs.getString("pos_code"),
                rs.getObject("id", UUID.class), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), override != null ? override : rs.getString("jt_name"),
                override, rs.getObject("job_title_id", UUID.class), rs.getString("jt_code"), rs.getString("jt_name"),
                rs.getObject("org_unit_id", UUID.class), rs.getString("ou_code"), rs.getString("ou_name"),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("le_code"),
                rs.getObject("location_id", UUID.class), rs.getString("loc_code"),
                rs.getObject("cost_centre_id", UUID.class), rs.getString("cc_code"),
                rs.getObject("reports_to_position_id", UUID.class), rs.getString("rep_code"),
                rs.getObject("grade_min_id", UUID.class), rs.getString("gmin_code"),
                rs.getObject("grade_max_id", UUID.class), rs.getString("gmax_code"),
                rs.getBigDecimal("fte_budget").setScale(2, RoundingMode.HALF_UP), rs.getString("status"),
                rs.getBoolean("is_critical"), rs.getObject("reorg_package_id", UUID.class), rs.getInt("pos_version"));
    }
}
