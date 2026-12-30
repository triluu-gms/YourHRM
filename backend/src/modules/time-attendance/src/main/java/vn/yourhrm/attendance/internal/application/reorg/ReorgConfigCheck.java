package vn.yourhrm.attendance.internal.application.reorg;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.attendance.internal.infra.AttInbox;
import vn.yourhrm.attendance.internal.infra.AttInbox.Outcome;
import vn.yourhrm.attendance.internal.infra.reorg.ReorgConfigStore;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.core.api.OrgStructure.OrgUnitInfo;
import vn.yourhrm.core.api.ReorgMappings;
import vn.yourhrm.core.api.ReorgMappings.EmployeeMapping;
import vn.yourhrm.core.api.ReorgRetroActivated;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * ATT-P2C-07 (decision 2026-12-30, Core question 8): a check only, on {@code core.ReorgRetroActivated}. Recalculation
 * per employee stays with {@code people.AssignmentChanged} (no second recompute here) and no configuration is copied.
 *
 * <p>For each unit of {@code affectedOrgUnitIds} that exists and is active on {@code affectedFrom}, the units its
 * people came from are the {@code fromOrgUnitId} of the package's employee mappings ({@link ReorgMappings}) to it.
 * The unit is reported when one of those former units had its own T&amp;A configuration the day before
 * {@code affectedFrom} (an ORG_UNIT policy assignment of a kind, or a schedule rule naming it) and the unit has none of
 * that kind on {@code affectedFrom}: its moved people then fall back to the employee-group / legal-entity / tenant
 * default. Both T&amp;A resolvers match the exact unit, so "own" is what the unit has itself; there is no inheritance
 * from a parent to check. A unit whose id stays the same (rename, move) keeps its configuration and is not reported.
 *
 * <p>One notification {@value #TEMPLATE} per reported unit to the holders of {@code att.period.close} on the unit's
 * legal entity (package code, unit, date range). Idempotent per package through T&amp;A's inbox (consumer
 * {@value #CONSUMER}): a redelivered event does nothing.
 */
@Component
public class ReorgConfigCheck {

    static final String CONSUMER = "att.ReorgConfigCheck";
    public static final String TEMPLATE = "att.ReorgUnitConfigMissing";
    private static final Logger log = LoggerFactory.getLogger(ReorgConfigCheck.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** One reported unit: the configuration kinds its former units had and it lacks. */
    public record Finding(UUID orgUnitId, String unitCode, String unitName, UUID legalEntityId, Set<String> missing,
            Set<UUID> formerOrgUnitIds) {
    }

    private final ReorgMappings mappings;
    private final OrgStructure orgs;
    private final ReorgConfigStore store;
    private final AttInbox inbox;
    private final Notifications notifications;
    private final TransactionTemplate attTx;
    private final TransactionTemplate coreTx;

    ReorgConfigCheck(ReorgMappings mappings, OrgStructure orgs, ReorgConfigStore store, AttInbox inbox,
            Notifications notifications, @Qualifier(AttDb.TX) PlatformTransactionManager attTm,
            PlatformTransactionManager coreTm) {
        this.mappings = mappings;
        this.orgs = orgs;
        this.store = store;
        this.inbox = inbox;
        this.notifications = notifications;
        this.attTx = new TransactionTemplate(attTm);
        this.attTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(ReorgRetroActivated e) {
        TenantContext ctx = TenantContext.optional().filter(c -> c.tenantId().equals(e.tenantId()))
                .orElseGet(() -> new TenantContext(e.tenantId(), null, "att.reorg", null, null));
        TenantContext.runWith(ctx, () -> {
            try {
                if (check(e) == Outcome.FAILED) {
                    log.warn("core.ReorgRetroActivated of package {} failed in T&A and is kept as a dead letter",
                            e.packageId());
                }
            } catch (RuntimeException ex) {
                log.warn("core.ReorgRetroActivated of package {} not recorded in the T&A inbox: {}", e.packageId(),
                        ex.toString());
            }
        });
    }

    /**
     * The check in a T&amp;A transaction through the inbox; Core is read and the notifications are written in a new
     * Core transaction inside it (after Core's commit the activation's own transaction is finished, so a Core call
     * must not join it). Core commits first: when T&amp;A then fails, a redelivery sends again under the same
     * de-duplication key.
     */
    public Outcome check(ReorgRetroActivated e) {
        UUID id = inbox.contentId(ReorgRetroActivated.TYPE, Map.of("packageId", e.packageId()));
        return attTx.execute(s -> inbox.handle(CONSUMER, id, ReorgRetroActivated.TYPE,
                () -> Boolean.TRUE.equals(coreTx.execute(c -> {
                    List<Finding> findings = findings(e);
                    findings.forEach(f -> notifications.send(request(e, f)));
                    return !findings.isEmpty();
                }))));
    }

    /** The units of the package left without the configuration their people had (see the class comment). */
    List<Finding> findings(ReorgRetroActivated e) {
        Map<UUID, Set<UUID>> former = new HashMap<>();
        for (EmployeeMapping m : mappings.employeeMappings(e.packageId())) {
            if (m.fromOrgUnitId() != null && m.toOrgUnitId() != null && !m.fromOrgUnitId().equals(m.toOrgUnitId())
                    && e.affectedOrgUnitIds().contains(m.toOrgUnitId())) {
                former.computeIfAbsent(m.toOrgUnitId(), k -> new LinkedHashSet<>()).add(m.fromOrgUnitId());
            }
        }
        if (former.isEmpty()) {
            return List.of();
        }
        return findings(former, orgs.find(former.keySet(), e.affectedFrom()), e.affectedFrom());
    }

    List<Finding> findings(Map<UUID, Set<UUID>> former, Map<UUID, OrgUnitInfo> units, LocalDate from) {
        Set<UUID> targets = new LinkedHashSet<>();
        for (UUID u : former.keySet()) {
            OrgUnitInfo info = units.get(u);
            if (info != null && info.active()) {
                targets.add(u);
            }
        }
        if (targets.isEmpty()) {
            return List.of();
        }
        Set<UUID> sources = new LinkedHashSet<>();
        targets.forEach(u -> sources.addAll(former.get(u)));
        Map<UUID, Set<String>> before = store.ownConfig(sources, from.minusDays(1));
        Map<UUID, Set<String>> now = store.ownConfig(targets, from);
        List<Finding> out = new ArrayList<>();
        for (UUID u : targets) {
            Set<String> had = new TreeSet<>();
            former.get(u).forEach(src -> had.addAll(before.getOrDefault(src, Set.of())));
            had.removeAll(now.getOrDefault(u, Set.of()));
            if (!had.isEmpty()) {
                OrgUnitInfo info = units.get(u);
                out.add(new Finding(u, info.code(), info.name(), info.legalEntityId(), had, former.get(u)));
            }
        }
        return out;
    }

    private SendRequest request(ReorgRetroActivated e, Finding f) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("packageCode", e.packageCode() == null ? "" : e.packageCode());
        payload.put("unitCode", f.unitCode() == null ? "" : f.unitCode());
        payload.put("unitName", f.unitName() == null ? "" : f.unitName());
        payload.put("fromDate", VN_DATE.format(e.affectedFrom()));
        payload.put("throughDate", VN_DATE.format(e.affectedThrough()));
        payload.put("missingVi", label(f.missing(), true));
        payload.put("missingEn", label(f.missing(), false));
        List<Audience> to = new ArrayList<>();
        to.add(Audience.permission(AttendancePermissions.PERIOD_CLOSE,
                f.legalEntityId() == null ? null : new AuthorizationTarget.LegalEntity(f.legalEntityId())));
        return new SendRequest(TEMPLATE, "att", new Recipients(null, to), payload, "core.org_unit", f.orgUnitId(),
                f.missing().contains(ReorgConfigStore.SCHEDULE) ? "/attendance/schedule-rules" : "/attendance/policies",
                "att-reorg-config:" + e.packageId() + ":" + f.orgUnitId(), null);
    }

    static String label(Set<String> missing, boolean vi) {
        List<String> parts = new ArrayList<>();
        for (String k : missing) {
            parts.add(switch (k) {
                case ReorgConfigStore.SCHEDULE -> vi ? "quy tắc lịch làm việc" : "schedule rule";
                case "TOLERANCE" -> vi ? "chính sách đi muộn / về sớm" : "late / early policy";
                case "OT_DETECTION" -> vi ? "chính sách nhận diện làm thêm giờ" : "overtime detection policy";
                case "TOIL" -> vi ? "chính sách nghỉ bù" : "time-off-in-lieu policy";
                default -> k;
            });
        }
        return String.join(", ", parts);
    }
}
