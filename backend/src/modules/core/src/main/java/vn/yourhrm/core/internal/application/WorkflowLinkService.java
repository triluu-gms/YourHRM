package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.application.WorkflowActionLinks.LinkRow;
import vn.yourhrm.core.internal.application.WorkflowActionLinks.Parsed;
import vn.yourhrm.core.internal.application.WorkflowEngine.ClientInfo;
import vn.yourhrm.core.internal.application.WorkflowEngine.TaskCommand;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * Approving from an e-mail / Zalo link without signing in (BR-CORE-059). The signed link in the request body
 * authenticates the call and binds its tenant and its recipient; the engine then acts as that recipient (channel
 * EMAIL_LINK / ZALO_LINK in the trail), with the same rules as in the app: the task must still be pending and
 * assigned to the recipient (or delegated by them), a rejection needs a reason, the recipient must still be an active
 * user. Process types that need step-up authentication are refused (403 {@code step-up-required}: open the app).
 * The page shows the process, step and requester names only, never the request's content (BR-CORE-074).
 */
@Service
public class WorkflowLinkService {

    private final WorkflowActionLinks links;
    private final WorkflowEngine engine;
    private final JdbcClient jdbc;
    private WorkflowLinkService self;

    public WorkflowLinkService(WorkflowActionLinks links, WorkflowEngine engine, JdbcClient jdbc) {
        this.links = links;
        this.engine = engine;
        this.jdbc = jdbc;
    }

    @Autowired
    void setSelf(@Lazy WorkflowLinkService self) {
        this.self = self;
    }

    /** What the approval page shows. {@code state}: PENDING, DECIDED (task no longer open for the recipient). */
    public record LinkView(String processNameVi, String processNameEn, String stepNameVi, String stepNameEn,
            String requesterName, Instant submittedAt, Instant expiresAt, String state, List<String> actions,
            String locale) {
    }

    public LinkView open(String token) {
        Parsed p = parse(token);
        return inTenant(p, null, () -> self.openInTenant(p));
    }

    public LinkView act(String token, WorkflowAction action, String comment, ClientInfo client) {
        if (action != WorkflowAction.APPROVE && action != WorkflowAction.REJECT) {
            throw ApiException.unprocessable("action-not-allowed", "A link can only approve or reject");
        }
        Parsed p = parse(token);
        UUID recipient = inTenant(p, null, () -> self.recipientInTenant(p));
        return inTenant(p, recipient, () -> self.actInTenant(p, action, comment, client));
    }

    @Transactional(readOnly = true)
    public LinkView openInTenant(Parsed p) {
        LinkRow row = links.verify(p, false);
        return view(row);
    }

    @Transactional(readOnly = true)
    public UUID recipientInTenant(Parsed p) {
        LinkRow row = links.verify(p, false);
        if (!engine.activeUser(p.tenantId(), row.recipient())) {
            throw WorkflowActionLinks.invalid();
        }
        return row.recipient();
    }

    @Transactional
    public LinkView actInTenant(Parsed p, WorkflowAction action, String comment, ClientInfo client) {
        LinkRow row = links.verify(p, true);
        if (stepUp(row.taskId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "step-up-required",
                    "This request needs a stronger sign-in; open it in YourHRM");
        }
        WorkflowEngine.Task task = engine.task(row.taskId());
        if (!"PENDING".equals(task.status())
                || !(task.assignee().equals(row.recipient()) || task.delegatedFrom(row.recipient()))) {
            throw ApiException.conflict("task-not-pending", "This task was already handled or moved to someone else");
        }
        ClientInfo viaLink = new ClientInfo(client.ip(), client.userAgent(), row.channel());
        engine.act(row.taskId(), new TaskCommand(action, comment, List.of(), null, null), viaLink);
        links.markUsed(p.tenantId(), row, action.name());
        return view(row);
    }

    private boolean stepUp(UUID taskId) {
        return jdbc.sql("""
                        select pt.requires_step_up from core.workflow_task t
                          join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                         where t.tenant_id = :t and t.id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", taskId).query(Boolean.class).single();
    }

    private LinkView view(LinkRow row) {
        UUID tenant = TenantContext.current().tenantId();
        record Head(String pvi, String pen, String svi, String sen, String requester, Instant submitted, String status,
                UUID assignee, boolean stepUp, String locale, String assignedVia, UUID original) {
        }
        Head h = jdbc.sql("""
                        select pt.name_vi, pt.name_en, i.approver_chain_snapshot -> (t.step_no - 1) ->> 'nameVi',
                               coalesce(i.approver_chain_snapshot -> (t.step_no - 1) ->> 'nameEn',
                                        i.approver_chain_snapshot -> (t.step_no - 1) ->> 'nameVi'),
                               coalesce(u.display_name, u.login, i.external_requester), i.submitted_at, t.status,
                               t.assignee_user_id, pt.requires_step_up,
                               (select locale from core.user_account r where r.tenant_id = t.tenant_id and r.id = :r),
                               t.assigned_via, t.original_assignee_user_id
                          from core.workflow_task t
                          join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                          left join core.user_account u on u.tenant_id = i.tenant_id and u.id = i.requester_user_id
                         where t.tenant_id = :t and t.id = :id""")
                .param("t", tenant).param("id", row.taskId()).param("r", row.recipient())
                .query((rs, n) -> new Head(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getTimestamp(6).toInstant(), rs.getString(7), rs.getObject(8, UUID.class),
                        rs.getBoolean(9), rs.getString(10), rs.getString(11), rs.getObject(12, UUID.class)))
                .single();
        boolean mine = h.assignee().equals(row.recipient())
                || ("DELEGATION".equals(h.assignedVia()) && row.recipient().equals(h.original()));
        boolean open = "PENDING".equals(h.status()) && mine;
        return new LinkView(h.pvi(), h.pen(), h.svi(), h.sen(), h.requester(), h.submitted(), row.expiresAt(),
                open ? "PENDING" : "DECIDED", open && !h.stepUp() ? WorkflowActionLinks.ACTIONS : List.of(),
                h.locale() == null ? "vi-VN" : h.locale());
    }

    private Parsed parse(String token) {
        return links.parse(token).orElseThrow(WorkflowActionLinks::invalid);
    }

    private <T> T inTenant(Parsed p, UUID user, Callable<T> op) {
        TenantContext ctx = new TenantContext(p.tenantId(), user, "action-link:" + p.linkId(),
                UUID.randomUUID().toString(), null);
        try {
            return TenantContext.callWith(ctx, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
