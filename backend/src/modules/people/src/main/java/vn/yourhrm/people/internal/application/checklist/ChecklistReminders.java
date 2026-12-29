package vn.yourhrm.people.internal.application.checklist;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.ChecklistView;
import vn.yourhrm.people.internal.application.checklist.ChecklistService.TaskView;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Daily checklist reminders (BR-PPL-063) through Core's notification centre: a "due soon" reminder once when an open
 * task enters the reminder lead ({@code hr.checklist_reminder_days_before}, per legal entity), then an "overdue"
 * reminder every day until the task is done, waived or the checklist closes. {@code last_reminded_on} keeps it to one
 * reminder per task and day; Core de-duplicates on the same key as well.
 */
@Service
public class ChecklistReminders {

    public record Result(int dueSoon, int overdue) {
    }

    private final HrDb db;
    private final ChecklistService checklists;
    private final Settings settings;

    public ChecklistReminders(HrDb db, ChecklistService checklists, Settings settings) {
        this.db = db;
        this.checklists = checklists;
        this.settings = settings;
    }

    @HrTransactional
    public Result run(LocalDate today) {
        record Row(UUID taskId, UUID checklistId, UUID legalEntityId, LocalDate due, LocalDate lastReminded) {
        }
        List<Row> rows = db.jdbc().sql("""
                        select k.id, c.id, c.legal_entity_id, k.due_date, k.last_reminded_on
                          from hr.checklist_task k
                          join hr.checklist c on c.tenant_id = k.tenant_id and c.id = k.checklist_id
                         where k.tenant_id = :t and k.status = 'OPEN' and c.status = 'OPEN'
                           and k.due_date is not null and k.due_date <= :horizon
                           and (k.last_reminded_on is null or k.last_reminded_on < :today)
                         order by k.due_date""")
                .param("t", TenantContext.current().tenantId()).param("today", today)
                .param("horizon", today.plusDays(366))
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class)))
                .list();
        Map<UUID, Long> leadByLe = new HashMap<>();
        Map<UUID, ChecklistView> loaded = new HashMap<>();
        int soon = 0;
        int overdue = 0;
        for (Row r : rows) {
            String event;
            if (r.due().isBefore(today)) {
                event = ChecklistCatalogues.EVENT_TASK_OVERDUE;
            } else {
                long lead = leadByLe.computeIfAbsent(r.legalEntityId() == null ? ChecklistService.NIL
                        : r.legalEntityId(), le -> lead(r.legalEntityId(), today));
                if (lead <= 0 || r.lastReminded() != null || r.due().isAfter(today.plusDays(lead))) {
                    continue;
                }
                event = ChecklistCatalogues.EVENT_TASK_DUE;
            }
            ChecklistView c = loaded.computeIfAbsent(r.checklistId(), checklists::load);
            TaskView t = c.tasks().stream().filter(x -> x.id().equals(r.taskId())).findFirst().orElse(null);
            if (t == null) {
                continue;
            }
            checklists.sendTo(c, t, event, event + ":" + t.id() + ":" + today);
            db.jdbc().sql("update hr.checklist_task set last_reminded_on = :d where tenant_id = :t and id = :id")
                    .param("d", today).param("t", TenantContext.current().tenantId()).param("id", r.taskId())
                    .update();
            if (event.equals(ChecklistCatalogues.EVENT_TASK_OVERDUE)) {
                overdue++;
            } else {
                soon++;
            }
        }
        return new Result(soon, overdue);
    }

    private long lead(UUID legalEntityId, LocalDate today) {
        try {
            return settings.longValue(ChecklistCatalogues.SETTING_REMINDER_DAYS,
                    new Settings.Scope(legalEntityId, null), today);
        } catch (RuntimeException e) {
            return 1;
        }
    }
}
