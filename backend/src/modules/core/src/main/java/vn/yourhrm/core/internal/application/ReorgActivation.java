package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.OrgRestructured;
import vn.yourhrm.core.api.OrgRestructured.UnitMapping;
import vn.yourhrm.core.api.OrgUnitMembers;
import vn.yourhrm.core.api.ReorgPackageStatusChanged;
import vn.yourhrm.core.api.ReorgRetroActivated;
import vn.yourhrm.core.internal.application.OrgUnitService.Attributes;
import vn.yourhrm.core.internal.application.OrgUnitService.OrgUnitView;
import vn.yourhrm.core.internal.application.PositionService.PositionView;
import vn.yourhrm.core.internal.application.ReorgStore.Change;
import vn.yourhrm.core.internal.application.ReorgStore.Mapping;
import vn.yourhrm.core.internal.application.ReorgStore.Pkg;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Applies a reorg package (P-02 step 5, BR-CORE-013/014; Dev1 core-p2): atomically, in one transaction, from its
 * effective date E: (1) units created by the package, parents before children; (2) renames, moves, manager / cost
 * centre / attribute changes; (3) the position mappings (positions of merged / split / dissolved units move to their
 * target; empty unmapped ones close, occupied unmapped ones refuse); (4) the closures of merged / split / dissolved
 * units, deepest first. New versions start at E and the covering ones end at E ({@code [)}, BRD "E − 1"); paths are
 * re-derived by {@link OrgUnitService}. Activation is refused while an active employee of a closing unit (People's
 * {@link OrgUnitMembers}) has no employee mapping.
 *
 * <p>The same {@link #apply} runs as a dry run ({@link #simulate}) for the impact analysis: in its own transaction,
 * rolled back, with event publication suppressed ({@link ReorgSimulation}).
 */
@Component
class ReorgActivation {

    private static final Logger log = LoggerFactory.getLogger(ReorgActivation.class);
    static final Set<String> CLOSING = Set.of("MERGE", "SPLIT", "DISSOLVE");
    /** Payroll's {@code pay.run.update} (catalogue code; Core does not depend on Payroll's classes). */
    static final String PAYROLL_RUN_UPDATE = "pay.run.update";
    /** T&amp;A's {@code att.period.close}. */
    static final String ATTENDANCE_PERIOD_CLOSE = "att.period.close";

    private final JdbcClient jdbc;
    private final ReorgStore store;
    private final OrgUnitService orgUnits;
    private final PositionService positions;
    private final ObjectProvider<OrgUnitMembers> members;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<Notifications> notifications;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final ReorgPayrollLocks payrollLocks;
    private final TransactionTemplate newTx;

    ReorgActivation(JdbcClient jdbc, ReorgStore store, OrgUnitService orgUnits, PositionService positions,
            ObjectProvider<OrgUnitMembers> members, ApplicationEventPublisher events,
            ObjectProvider<Notifications> notifications, AuditLog audit, BusinessClock clock,
            ReorgPayrollLocks payrollLocks, PlatformTransactionManager transactionManager) {
        this.payrollLocks = payrollLocks;
        this.jdbc = jdbc;
        this.store = store;
        this.orgUnits = orgUnits;
        this.positions = positions;
        this.members = members;
        this.events = events;
        this.notifications = notifications;
        this.audit = audit;
        this.clock = clock;
        this.newTx = new TransactionTemplate(transactionManager);
        this.newTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** What applying a package did (or would do). */
    static final class Applied {
        final Set<UUID> affected = new LinkedHashSet<>();
        final Set<UUID> created = new LinkedHashSet<>();
        final Set<UUID> closed = new LinkedHashSet<>();
        final Set<UUID> moved = new LinkedHashSet<>();
        final Set<UUID> managerChanged = new LinkedHashSet<>();
        final Set<UUID> legalEntities = new LinkedHashSet<>();
        final List<UnitMapping> unitMappings = new ArrayList<>();
        final List<UUID> positionsMoved = new ArrayList<>();
        final List<UUID> positionsClosed = new ArrayList<>();
    }

    /** A dry-run outcome: the effects, or the first blocking error. */
    record Simulation(Applied applied, ApiException error, Integer failedSeqNo) {
    }

    // ------------------------------------------------------------------------------------------------ dry run

    /** Applies the package in a rolled-back transaction (no events); returns what it did or the first error. */
    Simulation simulate(UUID packageId) {
        TenantContext ctx = TenantContext.current();
        return newTx.execute(status -> {
            status.setRollbackOnly();
            Pkg p = store.find(packageId).orElseThrow(() -> ApiException.notFound("Reorg package", packageId));
            Tracker tracker = new Tracker();
            try {
                Applied a = ReorgSimulation.run(() -> apply(p, store.changes(packageId), store.mappings(packageId),
                        tracker));
                return new Simulation(a, null, null);
            } catch (ApiException ex) {
                return new Simulation(null, ex, tracker.current);
            } catch (RuntimeException ex) {
                log.debug("Reorg simulation of {} in tenant {} failed", packageId, ctx.tenantId(), ex);
                return new Simulation(null, ApiException.unprocessable("reorg-simulation-failed",
                        rootMessage(ex)), tracker.current);
            }
        });
    }

    /** The change being applied (for error reports). */
    static final class Tracker {
        Integer current;
    }

    // ------------------------------------------------------------------------------------------------ activation

    /**
     * Effective-date job (NFR-CORE-015): activates every SCHEDULED package of the current tenant due on or before
     * {@code day}, each in its own transaction. A failing package stays SCHEDULED with its error and is retried by
     * the next run (idempotent). Returns the number activated.
     */
    int activateDue(LocalDate day) {
        List<UUID> due = newTx.execute(s -> store.due(day));
        int n = 0;
        for (UUID id : due == null ? List.<UUID>of() : due) {
            try {
                activate(id);
                n++;
            } catch (RuntimeException ex) {
                log.warn("Reorg package {} of tenant {} could not be activated: {}", id,
                        TenantContext.current().tenantId(), ex.getMessage());
            }
        }
        return n;
    }

    /**
     * Activates one package now (its effective date has come). Its own transaction; on failure the package keeps
     * its status and records the error ({@code error_message}), and the exception is rethrown.
     */
    void activate(UUID packageId) {
        try {
            newTx.executeWithoutResult(s -> activateInTx(packageId));
        } catch (RuntimeException ex) {
            String message = ex instanceof ApiException api ? api.code() + ": " + api.getMessage() : rootMessage(ex);
            newTx.executeWithoutResult(s -> jdbc.sql("""
                            update core.reorg_package set error_message = :m, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("m", truncate(message)).param("t", TenantContext.current().tenantId())
                    .param("id", packageId).update());
            throw ex;
        }
    }

    private void activateInTx(UUID packageId) {
        UUID tenant = TenantContext.current().tenantId();
        Pkg p = store.lock(packageId);
        if (!"SCHEDULED".equals(p.status()) && !"APPROVED".equals(p.status())) {
            if (Set.of("ACTIVATING", "ACTIVE", "ACTIVATED_WITH_ERRORS").contains(p.status())) {
                return; // already activated: idempotent re-run
            }
            throw ApiException.conflict("reorg-not-approved", "Package " + p.code() + " is " + p.status()
                    + "; only an approved package can be activated");
        }
        if (p.effectiveDate().isAfter(clock.today())) {
            throw ApiException.conflict("reorg-not-due", "Package " + p.code() + " takes effect on "
                    + p.effectiveDate());
        }
        List<Change> changes = store.changes(packageId);
        List<Mapping> mappings = store.mappings(packageId);
        // CORE-P2-04: Payroll may have locked a period of an affected legal entity since the submit
        payrollLocks.requireUnlocked(p, changes);
        Applied a = apply(p, changes, mappings, new Tracker());
        jdbc.sql("update core.reorg_change set status = 'APPLIED', error_message = null where tenant_id = :t and reorg_package_id = :p")
                .param("t", tenant).param("p", packageId).update();
        jdbc.sql("""
                        update core.reorg_mapping
                           set status = case when mapping_type = 'POSITION' then 'APPLIED' else 'CONFIRMED' end,
                               applied_at = case when mapping_type = 'POSITION' then now() end
                         where tenant_id = :t and reorg_package_id = :p""")
                .param("t", tenant).param("p", packageId).update();
        long employeeMappings = mappings.stream().filter(m -> "EMPLOYEE".equals(m.mappingType())).count();
        String next = employeeMappings > 0 ? "ACTIVATING" : "ACTIVE";
        jdbc.sql("""
                        update core.reorg_package
                           set status = :s, activated_at = now(), error_message = null,
                               mapping_completed_at = case when :s = 'ACTIVE' then now() end,
                               moved_count = case when :s = 'ACTIVE' then 0 end,
                               failed_count = case when :s = 'ACTIVE' then 0 end,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", next).param("t", tenant).param("id", packageId).update();
        audit.record(new BusinessAction("REORG_ACTIVATE", "core", "reorg_package", packageId, p.legalEntityId(),
                Map.of("code", p.code(), "effectiveDate", p.effectiveDate().toString(),
                        "created", String.valueOf(a.created.size()), "closed", String.valueOf(a.closed.size()),
                        "moved", String.valueOf(a.moved.size()), "positionsMoved", String.valueOf(a.positionsMoved.size()),
                        "retro", String.valueOf(p.retro()))));
        boolean retro = p.effectiveDate().isBefore(clock.today()) || p.retro();
        events.publishEvent(new OrgRestructured(tenant, packageId, p.code(), p.effectiveDate(), a.affected,
                a.created, a.closed, a.moved, a.managerChanged, a.legalEntities, a.unitMappings,
                (int) employeeMappings, a.positionsMoved.size(), retro, p.payrollLockedThrough()));
        LocalDate affectedThrough = clock.today().minusDays(1);
        if (retro && !p.effectiveDate().isAfter(affectedThrough)) {
            // CORE-P2-04: Payroll and T&A reprocess the periods computed on the old structure
            events.publishEvent(new ReorgRetroActivated(tenant, packageId, p.code(), a.legalEntities, a.affected,
                    p.effectiveDate(), affectedThrough));
        }
        events.publishEvent(new ReorgPackageStatusChanged(tenant, packageId, p.code(), p.status(), next,
                p.effectiveDate(), null, null));
        notifyActivated(p, retro, a.legalEntities, affectedThrough);
    }

    private void notifyActivated(Pkg p, boolean retro, Set<UUID> legalEntities, LocalDate affectedThrough) {
        Notifications n = notifications.getIfAvailable();
        if (n == null) {
            return;
        }
        Map<String, Object> payload = Map.of("code", p.code(), "name", p.name(),
                "effectiveDate", p.effectiveDate().toString());
        String link = "/core/reorg-packages/" + p.id();
        Set<UUID> users = new HashSet<>();
        if (p.createdBy() != null) {
            users.add(p.createdBy());
        }
        List<Audience> hr = p.legalEntityId() == null ? List.of()
                : List.of(Audience.role(SystemRoleCodes.HR_ADMIN, new AuthorizationTarget.LegalEntity(p.legalEntityId())));
        n.send(new SendRequest(PositionCatalogues.REORG_ACTIVATED, "core", new Recipients(users, hr), payload,
                "core.reorg_package", p.id(), link, "reorg-activated:" + p.id(), null));
        if (retro) {
            // BR-CORE-015 / CORE-P2-04: the people who run attendance and payroll of the affected legal entities hear
            // about the affected periods; the modules themselves react to core.ReorgRetroActivated.
            List<Audience> periodOwners = new ArrayList<>(hr);
            for (UUID le : legalEntities) {
                AuthorizationTarget target = new AuthorizationTarget.LegalEntity(le);
                periodOwners.add(Audience.permission(PAYROLL_RUN_UPDATE, target));
                periodOwners.add(Audience.permission(ATTENDANCE_PERIOD_CLOSE, target));
            }
            Map<String, Object> retroPayload = Map.of("code", p.code(), "name", p.name(),
                    "effectiveDate", p.effectiveDate().toString(), "affectedThrough", affectedThrough.toString());
            n.send(new SendRequest(PositionCatalogues.REORG_RETRO_ACTIVATED, "core",
                    new Recipients(users, periodOwners), retroPayload, "core.reorg_package", p.id(), link,
                    "reorg-retro:" + p.id(), null));
        }
    }

    // ------------------------------------------------------------------------------------------------ apply

    /** Applies every change of the package from its effective date (caller's transaction). */
    Applied apply(Pkg p, List<Change> changes, List<Mapping> mappings, Tracker tracker) {
        LocalDate e = p.effectiveDate();
        Applied out = new Applied();
        orgUnits.lockTree();
        requireEmployeesMapped(changes, mappings, e);

        // (1) creations, parents first
        List<Change> creates = new ArrayList<>(changes.stream().filter(c -> "CREATE".equals(c.changeType())).toList());
        Set<UUID> pending = new HashSet<>(creates.stream().map(Change::targetOrgUnitId).toList());
        while (!creates.isEmpty()) {
            Change next = creates.stream().filter(c -> c.newParentId() == null || !pending.contains(c.newParentId()))
                    .findFirst().orElseThrow(() -> ApiException.unprocessable("reorg-create-cycle",
                            "The units created by the package reference each other as parents"));
            tracker.current = next.seqNo();
            Attributes a = createAttributes(p, next);
            out.moved.addAll(orgUnits.applyCreate(next.targetOrgUnitId(), e, a, p.id()));
            out.created.add(next.targetOrgUnitId());
            out.affected.add(next.targetOrgUnitId());
            out.legalEntities.add(a.legalEntityId());
            if (a.managerUserId() != null || a.managerPositionId() != null) {
                out.managerChanged.add(next.targetOrgUnitId());
            }
            pending.remove(next.targetOrgUnitId());
            creates.remove(next);
        }

        // (2) attribute changes and moves, in package order
        for (Change c : changes) {
            if ("CREATE".equals(c.changeType()) || CLOSING.contains(c.changeType())) {
                continue;
            }
            tracker.current = c.seqNo();
            OrgUnitView cur = current(c.orgUnitId(), e);
            Attributes before = cur.attributes();
            Attributes after = changed(c, before);
            Set<UUID> moved = orgUnits.applyChange(c.orgUnitId(), e, after, p.id());
            out.affected.add(c.orgUnitId());
            out.legalEntities.add(cur.legalEntityId());
            if (!Objects.equals(before.parentId(), after.parentId())) {
                out.moved.addAll(moved);
                out.moved.add(c.orgUnitId());
            }
            if (!Objects.equals(before.managerUserId(), after.managerUserId())
                    || !Objects.equals(before.managerPositionId(), after.managerPositionId())) {
                out.managerChanged.add(c.orgUnitId());
            }
        }

        // (3) positions of closing units
        Map<UUID, List<Change>> closing = closingSources(changes);
        Map<UUID, Mapping> positionMappings = new HashMap<>();
        for (Mapping m : mappings) {
            if ("POSITION".equals(m.mappingType())) {
                positionMappings.put(m.positionId(), m);
            }
        }
        for (Mapping m : positionMappings.values()) {
            tracker.current = null;
            positions.moveForReorg(m.positionId(), m.toOrgUnitId(), e, p.id());
            out.positionsMoved.add(m.positionId());
            out.affected.add(m.toOrgUnitId());
        }
        for (UUID source : closing.keySet()) {
            for (PositionView pos : positions.openPositionsOf(source, e)) {
                if (positionMappings.containsKey(pos.id())) {
                    continue;
                }
                if (!positions.holderMap(List.of(pos.id()), e).getOrDefault(pos.id(), List.of()).isEmpty()) {
                    throw ApiException.unprocessable("unmapped-occupied-position", "Position " + pos.code()
                            + " of a closing unit has holders but no target unit",
                            Map.of("positionId", pos.id().toString(), "orgUnitId", source.toString()));
                }
                positions.closeForReorg(pos.id(), e, p.id());
                out.positionsClosed.add(pos.id());
            }
        }

        // (4) closures, deepest first
        Map<UUID, Integer> depth = new LinkedHashMap<>();
        for (UUID source : closing.keySet()) {
            depth.put(source, current(source, e).depth());
        }
        List<UUID> order = new ArrayList<>(depth.keySet());
        order.sort(Comparator.comparing((UUID u) -> depth.get(u)).reversed());
        for (UUID source : order) {
            List<Change> cs = closing.get(source);
            tracker.current = cs.getFirst().seqNo();
            out.legalEntities.add(current(source, e).legalEntityId());
            boolean close = cs.stream().anyMatch(c -> !"SPLIT".equals(c.changeType())
                    || !Boolean.FALSE.equals(c.attributes().get("closeSource")));
            if (close) {
                orgUnits.applyClose(source, e, p.id());
                out.closed.add(source);
            }
            out.affected.add(source);
            for (Change c : cs) {
                if (c.targetOrgUnitId() != null) {
                    out.unitMappings.add(new UnitMapping(source, c.targetOrgUnitId(), c.changeType()));
                    out.affected.add(c.targetOrgUnitId());
                }
            }
        }
        out.affected.addAll(out.moved);
        out.legalEntities.remove(null);
        return out;
    }

    /** BR-CORE-014: every active employee of a closing unit needs an employee mapping. */
    private void requireEmployeesMapped(List<Change> changes, List<Mapping> mappings, LocalDate e) {
        Set<UUID> mapped = new HashSet<>();
        for (Mapping m : mappings) {
            if ("EMPLOYEE".equals(m.mappingType())) {
                mapped.add(m.employmentId());
            }
        }
        OrgUnitMembers source = members.getIfAvailable(() -> OrgUnitMembers.NONE);
        List<String> missing = new ArrayList<>();
        for (UUID unit : closingSources(changes).keySet()) {
            for (OrgUnitMembers.Member m : source.activeIn(unit, e)) {
                if (!mapped.contains(m.employmentId())) {
                    missing.add(m.employeeNo() == null ? m.employmentId().toString() : m.employeeNo());
                }
            }
        }
        if (!missing.isEmpty()) {
            throw ApiException.unprocessable("unmapped-employees", missing.size()
                    + " active employee(s) of closing units have no target unit: " + String.join(", ", missing),
                    Map.of("employees", missing));
        }
    }

    /** Closing source unit → its MERGE / SPLIT / DISSOLVE changes. */
    static Map<UUID, List<Change>> closingSources(List<Change> changes) {
        Map<UUID, List<Change>> out = new LinkedHashMap<>();
        for (Change c : changes) {
            if (CLOSING.contains(c.changeType())) {
                out.computeIfAbsent(c.orgUnitId(), k -> new ArrayList<>()).add(c);
            }
        }
        return out;
    }

    private OrgUnitView current(UUID unit, LocalDate e) {
        return orgUnits.findAt(unit, e).orElseThrow(() -> ApiException.unprocessable("no-version-at-date",
                "Org unit " + unit + " is not in effect on " + e));
    }

    /** Attributes of a unit created by a CREATE change. */
    static Attributes createAttributes(Pkg p, Change c) {
        Map<String, Object> m = c.attributes();
        UUID le = uuid(m, "legalEntityId");
        return new Attributes(text(m, "nameVi"), text(m, "nameEn"), uuid(m, "typeId"), c.newParentId(),
                le != null ? le : p.legalEntityId(), uuid(m, "locationId"), uuid(m, "costCentreId"),
                uuid(m, "managerUserId"), integer(m, "sortOrder"), uuid(m, "managerPositionId"));
    }

    /** The attributes after a RENAME / MOVE / CHANGE_* change; keys present in the change override, even as null. */
    static Attributes changed(Change c, Attributes b) {
        Map<String, Object> m = c.attributes();
        String nameVi = b.nameVi();
        String nameEn = b.nameEn();
        UUID type = b.typeId();
        UUID parent = b.parentId();
        UUID loc = b.locationId();
        UUID cc = b.costCentreId();
        UUID mgr = b.managerUserId();
        UUID mpos = b.managerPositionId();
        Integer sort = b.sortOrder();
        switch (c.changeType()) {
            case "RENAME" -> {
                nameVi = text(m, "nameVi");
                if (m.containsKey("nameEn")) {
                    nameEn = text(m, "nameEn");
                }
            }
            case "MOVE" -> parent = c.newParentId();
            case "CHANGE_MANAGER" -> {
                if (m.containsKey("managerUserId")) {
                    mgr = uuid(m, "managerUserId");
                }
                if (m.containsKey("managerPositionId")) {
                    mpos = uuid(m, "managerPositionId");
                }
            }
            case "CHANGE_COST_CENTRE" -> cc = uuid(m, "costCentreId");
            case "CHANGE_ATTRIBUTES" -> {
                if (m.containsKey("nameVi")) {
                    nameVi = text(m, "nameVi");
                }
                if (m.containsKey("nameEn")) {
                    nameEn = text(m, "nameEn");
                }
                if (m.containsKey("typeId")) {
                    type = uuid(m, "typeId");
                }
                if (m.containsKey("locationId")) {
                    loc = uuid(m, "locationId");
                }
                if (m.containsKey("costCentreId")) {
                    cc = uuid(m, "costCentreId");
                }
                if (m.containsKey("sortOrder")) {
                    sort = integer(m, "sortOrder");
                }
            }
            default -> throw new IllegalArgumentException(c.changeType());
        }
        return new Attributes(nameVi, nameEn, type, parent, b.legalEntityId(), loc, cc, mgr, sort, mpos);
    }

    static UUID uuid(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null || v.toString().isBlank() ? null : UUID.fromString(v.toString());
    }

    static String text(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : v.toString();
    }

    static Integer integer(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v instanceof Number n ? n.intValue() : v == null ? null : Integer.valueOf(v.toString());
    }

    static Optional<String> optionalText(Map<String, Object> m, String key) {
        return Optional.ofNullable(text(m, key));
    }

    private static String rootMessage(Throwable ex) {
        Throwable t = ex;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private static String truncate(String s) {
        return s == null || s.length() <= 1000 ? s : s.substring(0, 1000);
    }
}
