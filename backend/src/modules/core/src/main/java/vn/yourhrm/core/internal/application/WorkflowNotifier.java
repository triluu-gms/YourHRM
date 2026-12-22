package vn.yourhrm.core.internal.application;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.core.api.ApprovalChannelAdapter;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepAssigned;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;

/**
 * Notifies approvers and requesters of workflow activity (US-CORE-063): a task assigned (or reassigned), a request
 * returned, a final decision. Runs in the engine's transaction, so the inbox item commits with the change. A
 * notification problem is logged and never blocks the approval. Dedupe keys make redelivered events harmless.
 */
@Component
public class WorkflowNotifier {

    private static final Logger log = LoggerFactory.getLogger(WorkflowNotifier.class);

    /** Admin SPA route of the request detail (`workflowRequestDetailRoute`); the instance id is appended. */
    private static final String REQUEST_LINK = "/core/workflow/requests/";

    /** Public SPA route of the one-time approval page; the signed link goes in the fragment (never sent to servers). */
    static final String APPROVAL_LINK_ROUTE = "/approval-link#";

    private final NotificationService notifications;
    private final JdbcClient jdbc;
    private final WorkflowActionLinks links;
    private final ApprovalChannelGate channels;
    private final String baseUrl;

    public WorkflowNotifier(NotificationService notifications, JdbcClient jdbc, WorkflowActionLinks links,
            ApprovalChannelGate channels, @Value("${yhrm.app.base-url:http://localhost:5173}") String baseUrl) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.links = links;
        this.channels = channels;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    @EventListener
    void on(StepAssigned e) {
        record Info(String requester, String processVi, String processEn, String stepVi, String stepEn,
                boolean stepUp, String stepType) {
        }
        Info info = jdbc.sql("""
                        select coalesce(u.display_name, u.login, i.external_requester), pt.name_vi, pt.name_en,
                               i.approver_chain_snapshot -> (:n - 1) ->> 'nameVi',
                               coalesce(i.approver_chain_snapshot -> (:n - 1) ->> 'nameEn',
                                        i.approver_chain_snapshot -> (:n - 1) ->> 'nameVi'),
                               pt.requires_step_up,
                               (select step_type from core.workflow_task t where t.tenant_id = i.tenant_id and t.id = :task)
                          from core.workflow_instance i
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                          left join core.user_account u on u.tenant_id = i.tenant_id and u.id = i.requester_user_id
                         where i.tenant_id = :t and i.id = :i""")
                .param("t", e.tenantId()).param("i", e.instanceId()).param("n", e.stepNo()).param("task", e.taskId())
                .query((rs, n) -> new Info(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getString(7)))
                .single();
        boolean en = english(e.tenantId(), e.assigneeUserId());
        String processName = en ? info.processEn() : info.processVi();
        String stepName = en ? info.stepEn() : info.stepVi();
        // BR-CORE-059: one-time links only where no step-up is needed and there is something to decide
        boolean quick = !info.stepUp() && !"FYI".equals(info.stepType());
        String quickActions = "";
        if (quick && links.enabled()) {
            String token = links.issue(e.tenantId(), e.taskId(), e.assigneeUserId(), "EMAIL_LINK");
            quickActions = (en ? "\n\nApprove or reject without signing in (one use, valid 72 hours): "
                    : "\n\nDuyệt hoặc từ chối không cần đăng nhập (dùng một lần, hiệu lực 72 giờ): ")
                    + baseUrl + APPROVAL_LINK_ROUTE + token;
        }
        if (quick) {
            for (ApprovalChannelAdapter adapter : channels.adaptersFor(e.tenantId())) {
                String token = links.issue(e.tenantId(), e.taskId(), e.assigneeUserId(), adapter.channel());
                String url = baseUrl + APPROVAL_LINK_ROUTE + token;
                afterCommit(() -> {
                    try {
                        adapter.sendApprovalLink(e.tenantId(), e.assigneeUserId(), processName, stepName, url);
                    } catch (RuntimeException ex) {
                        log.warn("Approval link via {} not sent", adapter.channel(), ex);
                    }
                });
            }
        }
        send(CoreNotificationTemplates.TASK_ASSIGNED, e.assigneeUserId(), Map.of(
                "processName", processName,
                "stepName", stepName,
                "requesterName", info.requester(),
                "quickActions", quickActions),
                // the request detail is where the assignee acts on the task; there is no per-task page
                "core.workflow_task", e.taskId(), REQUEST_LINK + e.instanceId(),
                "wf-task:" + e.taskId() + ":" + e.assigneeUserId());
    }

    @EventListener
    void on(StepCompleted e) {
        if (!"RETURNED".equals(e.outcome())) {
            return;
        }
        // a request may be returned several times: no dedupe key
        notifyRequester(e.tenantId(), e.instanceId(), CoreNotificationTemplates.REQUEST_RETURNED, null, null);
    }

    @EventListener
    void on(WorkflowCompleted e) {
        notifyRequester(e.tenantId(), e.instanceId(), CoreNotificationTemplates.REQUEST_DECIDED, e.outcome(),
                "wf-decided:" + e.instanceId());
    }

    private void notifyRequester(UUID tenant, UUID instanceId, String event, String outcome, String dedupeKey) {
        record Info(UUID requester, String processVi, String processEn) {
        }
        Info info = jdbc.sql("""
                        select i.requester_user_id, pt.name_vi, pt.name_en from core.workflow_instance i
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                         where i.tenant_id = :t and i.id = :i""")
                .param("t", tenant).param("i", instanceId)
                .query((rs, n) -> new Info(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).single();
        if (info.requester() == null) {
            return; // an external requester (platform operator) has no inbox in the tenant
        }
        boolean en = english(tenant, info.requester());
        Map<String, Object> payload = outcome == null
                ? Map.of("processName", en ? info.processEn() : info.processVi())
                : Map.of("processName", en ? info.processEn() : info.processVi(), "outcome", outcomeText(outcome, en));
        send(event, info.requester(), payload, "core.workflow_instance", instanceId,
                REQUEST_LINK + instanceId, dedupeKey);
    }

    private void send(String event, UUID to, Map<String, Object> payload, String refType, UUID refId, String link,
            String dedupeKey) {
        try {
            notifications.send(new SendRequest(event, "core", Recipients.users(to), payload, refType, refId, link,
                    dedupeKey, null));
        } catch (RuntimeException ex) {
            log.warn("Workflow notification {} to {} not sent", event, to, ex);
        }
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }

    private boolean english(UUID tenant, UUID user) {
        return "en-US".equals(jdbc.sql("select locale from core.user_account where tenant_id = :t and id = :u")
                .param("t", tenant).param("u", user).query(String.class).optional().orElse("vi-VN"));
    }

    private static String outcomeText(String outcome, boolean en) {
        return switch (outcome) {
            case "APPROVED" -> en ? "approved" : "đã được duyệt";
            case "REJECTED" -> en ? "rejected" : "bị từ chối";
            case "WITHDRAWN" -> en ? "withdrawn" : "đã rút lại";
            case "CANCELLED" -> en ? "cancelled" : "đã bị hủy";
            default -> outcome;
        };
    }
}
