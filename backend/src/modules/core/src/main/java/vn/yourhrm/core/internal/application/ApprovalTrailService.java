package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.internal.application.WorkflowQueryService.TrailEntry;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.core.internal.infra.TemplateRenderer;
import vn.yourhrm.core.internal.infra.TemplateRenderer.RichText;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The printable approval trail (BR-CORE-061, US-CORE-060): the immutable {@code workflow_action_log} of a request
 * (who, on behalf of whom, when, action, comment, attachments, channel, IP and device) rendered to PDF/A in Vietnamese
 * (VN-10) under the legal entity's letterhead, and the same trail as the {@code wf.*} merge fields of document
 * templates ({@link DocumentTemplateRegistry#WORKFLOW_FIELDS}).
 */
@Service
public class ApprovalTrailService {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(VN);
    private static final DateTimeFormatter DATE_TIME_SEC = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(VN);
    /** Actions of {@code workflow_action_log_action_ck}, in Vietnamese. */
    static final Map<String, String> ACTIONS = Map.ofEntries(Map.entry("SUBMIT", "Gửi đề nghị"),
            Map.entry("APPROVE", "Phê duyệt"), Map.entry("REJECT", "Từ chối"), Map.entry("RETURN", "Trả lại"),
            Map.entry("REQUEST_INFO", "Yêu cầu bổ sung"), Map.entry("PROVIDE_INFO", "Bổ sung thông tin"),
            Map.entry("WITHDRAW", "Rút đề nghị"), Map.entry("FORWARD", "Chuyển tiếp"),
            Map.entry("COMMENT", "Bình luận"), Map.entry("ATTACH", "Đính kèm tệp"),
            Map.entry("REASSIGN", "Chuyển giao"), Map.entry("DELEGATE", "Ủy quyền"), Map.entry("SKIP", "Bỏ qua bước"),
            Map.entry("ESCALATE", "Chuyển cấp trên"), Map.entry("REMIND", "Nhắc việc"),
            Map.entry("AUTO_APPROVE", "Tự động phê duyệt"), Map.entry("AUTO_REJECT", "Tự động từ chối"),
            Map.entry("CANCEL", "Hủy"), Map.entry("RERESOLVE", "Xác định lại người duyệt"),
            Map.entry("COMPLETE", "Kết thúc"));
    static final Map<String, String> STATUSES = Map.of("IN_PROGRESS", "Đang xử lý", "RETURNED", "Đã trả lại",
            "INFO_REQUESTED", "Chờ bổ sung thông tin", "APPROVED", "Đã phê duyệt", "REJECTED", "Bị từ chối",
            "WITHDRAWN", "Đã rút", "CANCELLED", "Đã hủy");
    private static final Map<String, String> CHANNELS = Map.of("WEB", "Web", "MOBILE", "Di động", "EMAIL_LINK",
            "Liên kết e-mail", "ZALO_LINK", "Liên kết Zalo", "API", "API", "SYSTEM", "Hệ thống");

    /** The request header of the trail. */
    record Head(UUID instanceId, String processCode, String processName, String requesterName, String onBehalfOfName,
            String legalName, UUID legalEntityId, UUID letterheadDocId, String status, String outcome,
            Instant submittedAt, Instant completedAt) {
    }

    private final JdbcClient jdbc;
    private final WorkflowQueryService queries;
    private final DocumentService documents;
    private final TemplateRenderer renderer;
    private final AuditWriter audit;
    private final BusinessClock clock;

    public ApprovalTrailService(JdbcClient jdbc, WorkflowQueryService queries, DocumentService documents,
            TemplateRenderer renderer, AuditWriter audit, BusinessClock clock) {
        this.jdbc = jdbc;
        this.queries = queries;
        this.documents = documents;
        this.renderer = renderer;
        this.audit = audit;
        this.clock = clock;
    }

    /** The PDF/A trail of a request the caller may see (same visibility as the request detail); audited PRINT. */
    @Transactional
    public byte[] printPdf(UUID instanceId) {
        queries.visible(instanceId, false);
        Head head = head(instanceId);
        List<TrailEntry> trail = queries.trail(instanceId);
        byte[] pdf = renderer.renderHtml(page(head, trail, names(trail), attachmentNames(trail)));
        audit.append(AuditWriter.Event.ofCurrentActor("PRINT", "core", "workflow_instance", instanceId,
                head.legalEntityId(), Map.of("document", "APPROVAL_TRAIL", "entries", String.valueOf(trail.size())),
                false));
        return pdf;
    }

    /**
     * The {@code wf.*} merge values of a request, for a document the owner module generates after its approval. No
     * visibility check: the generating module has authorised its own operation (as for its other merge data).
     */
    @Transactional(readOnly = true)
    public Map<String, Object> mergeValues(UUID instanceId) {
        Head head = head(instanceId);
        List<TrailEntry> trail = queries.trail(instanceId);
        Map<UUID, String> names = names(trail);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("wf.process_name", head.processName());
        out.put("wf.requester", head.requesterName());
        out.put("wf.submitted_at", format(head.submittedAt(), DATE_TIME));
        out.put("wf.status", STATUSES.getOrDefault(head.status(), head.status()));
        out.put("wf.completed_at", format(head.completedAt(), DATE_TIME));
        String finalApprover = "";
        if (head.completedAt() != null) {
            for (TrailEntry e : trail) {
                if (Set.of("APPROVE", "REJECT").contains(e.action()) && e.actorUserId() != null) {
                    finalApprover = nz(e.actorName());
                }
            }
        }
        out.put("wf.final_approver", finalApprover);
        List<String> lines = new ArrayList<>();
        StringBuilder html = new StringBuilder("<table class=\"wf-trail\" style=\"width:100%;border-collapse:collapse\">")
                .append("<thead><tr>").append(th("Thời điểm")).append(th("Bước")).append(th("Người thực hiện"))
                .append(th("Hành động")).append(th("Ý kiến")).append("</tr></thead><tbody>");
        for (TrailEntry e : trail) {
            if (isNoise(e)) {
                continue;
            }
            String when = format(e.occurredAt(), DATE_TIME);
            String who = actor(e, names);
            String what = ACTIONS.getOrDefault(e.action(), e.action());
            String comment = nz(e.comment());
            lines.add(when + " – " + who + " – " + what + (comment.isBlank() ? "" : ": " + comment));
            html.append("<tr>").append(td(when)).append(td(e.stepNo() == null ? "" : String.valueOf(e.stepNo())))
                    .append(td(who)).append(td(what)).append(td(comment)).append("</tr>");
        }
        html.append("</tbody></table>");
        out.put("wf.trail", new RichText(String.join("\n", lines), html.toString()));
        return out;
    }

    /** Sample {@code wf.*} values for template previews. */
    static Map<String, Object> sampleValues() {
        Map<String, Object> out = new LinkedHashMap<>();
        DocumentTemplateRegistry.WORKFLOW_FIELDS.forEach(f -> out.put(f.key(), f.sample()));
        String sample = Objects.requireNonNullElse(out.get("wf.trail"), "").toString();
        out.put("wf.trail", new RichText(sample.replace("; ", "\n"), "<p>" + TemplateRenderer.escape(sample) + "</p>"));
        return out;
    }

    // ------------------------------------------------------------------------------------------------ page

    private String page(Head h, List<TrailEntry> trail, Map<UUID, String> names, Map<UUID, String> files) {
        StringBuilder b = new StringBuilder("""
                <!DOCTYPE html><html><head><meta charset="utf-8"/><title>Vết phê duyệt</title><style>
                @page { size: A4 landscape; margin: 14mm 12mm; }
                body { font-size: 9.5pt; color: #111; }
                h1 { font-size: 15pt; text-align: center; margin: 6px 0 10px; }
                .head td { padding: 2px 8px 2px 0; vertical-align: top; }
                .head td.k { color: #555; white-space: nowrap; }
                table.trail { width: 100%; border-collapse: collapse; margin-top: 10px; table-layout: fixed; }
                table.trail th, table.trail td { border: 0.5pt solid #888; padding: 3px 4px; vertical-align: top;
                  word-wrap: break-word; }
                table.trail th { background: #eee; text-align: left; }
                .letterhead { width: 100%; max-height: 90px; }
                .foot { margin-top: 10px; color: #555; font-size: 8pt; }
                </style></head><body>""");
        if (h.letterheadDocId() != null) {
            letterhead(h.letterheadDocId()).ifPresent(img -> b.append("<img class=\"letterhead\" src=\"")
                    .append(TemplateRenderer.dataUri(img)).append("\"/>"));
        }
        b.append("<h1>VẾT PHÊ DUYỆT</h1><table class=\"head\">");
        row(b, "Quy trình", h.processName() + " (" + h.processCode() + ")");
        row(b, "Mã yêu cầu", h.instanceId().toString());
        if (!h.legalName().isBlank()) {
            row(b, "Pháp nhân", h.legalName());
        }
        row(b, "Người đề nghị", h.requesterName()
                + (h.onBehalfOfName().isBlank() ? "" : " (thay mặt " + h.onBehalfOfName() + ")"));
        row(b, "Gửi lúc", format(h.submittedAt(), DATE_TIME_SEC));
        row(b, "Trạng thái", STATUSES.getOrDefault(h.status(), h.status())
                + (h.outcome() == null ? "" : " – kết quả: " + STATUSES.getOrDefault(h.outcome(), h.outcome())));
        if (h.completedAt() != null) {
            row(b, "Hoàn tất lúc", format(h.completedAt(), DATE_TIME_SEC));
        }
        b.append("</table><table class=\"trail\"><colgroup><col style=\"width:4%\"/><col style=\"width:11%\"/>")
                .append("<col style=\"width:5%\"/><col style=\"width:14%\"/><col style=\"width:10%\"/>")
                .append("<col style=\"width:11%\"/><col style=\"width:20%\"/><col style=\"width:11%\"/>")
                .append("<col style=\"width:14%\"/></colgroup><thead><tr>")
                .append(th("STT")).append(th("Thời điểm")).append(th("Bước")).append(th("Người thực hiện"))
                .append(th("Hành động")).append(th("Trạng thái")).append(th("Ý kiến")).append(th("Tệp đính kèm"))
                .append(th("Kênh / IP / thiết bị")).append("</tr></thead><tbody>");
        int no = 0;
        for (TrailEntry e : trail) {
            String transition = e.fromStatus() == null && e.toStatus() == null ? ""
                    : STATUSES.getOrDefault(nz(e.fromStatus()), nz(e.fromStatus())) + " → "
                            + STATUSES.getOrDefault(nz(e.toStatus()), nz(e.toStatus()));
            List<String> attached = e.attachmentIds().stream().map(id -> files.getOrDefault(id, id.toString())).toList();
            String device = String.join(" · ", List.of(CHANNELS.getOrDefault(nz(e.channel()), nz(e.channel())),
                    nz(e.clientIp()), abbreviate(nz(e.userAgent()), 70)).stream().filter(s -> !s.isBlank()).toList());
            b.append("<tr>").append(td(String.valueOf(++no))).append(td(format(e.occurredAt(), DATE_TIME_SEC)))
                    .append(td(e.stepNo() == null ? "" : String.valueOf(e.stepNo()))).append(td(actor(e, names)))
                    .append(td(ACTIONS.getOrDefault(e.action(), e.action()))).append(td(transition))
                    .append(td(nz(e.comment()))).append(td(String.join(", ", attached))).append(td(device))
                    .append("</tr>");
        }
        b.append("</tbody></table><p class=\"foot\">")
                .append(TemplateRenderer.escape("Bản in từ nhật ký phê duyệt bất biến của hệ thống lúc "
                        + format(clock.now(), DATE_TIME_SEC) + " (giờ Việt Nam)."))
                .append("</p></body></html>");
        return b.toString();
    }

    private static void row(StringBuilder b, String key, String value) {
        b.append("<tr><td class=\"k\">").append(TemplateRenderer.escape(key)).append("</td><td>")
                .append(TemplateRenderer.escape(value)).append("</td></tr>");
    }

    private static String th(String s) {
        return "<th style=\"border:0.5pt solid #888;padding:3px;text-align:left\">" + TemplateRenderer.escape(s)
                + "</th>";
    }

    private static String td(String s) {
        return "<td style=\"border:0.5pt solid #888;padding:3px;vertical-align:top\">" + TemplateRenderer.escape(s)
                + "</td>";
    }

    /** System bookkeeping rows do not belong in a document's trail field (the full PDF keeps them). */
    private static boolean isNoise(TrailEntry e) {
        return Set.of("COMPLETE", "REMIND").contains(e.action());
    }

    private static String actor(TrailEntry e, Map<UUID, String> names) {
        String who = e.actorUserId() == null ? "Hệ thống" : nz(e.actorName());
        if (e.onBehalfOfUserId() != null) {
            who += " (thay mặt " + names.getOrDefault(e.onBehalfOfUserId(), e.onBehalfOfUserId().toString()) + ")";
        }
        return who;
    }

    // ------------------------------------------------------------------------------------------------ data

    private Head head(UUID instanceId) {
        return jdbc.sql("""
                        select i.id, i.process_type_code, pt.name_vi, coalesce(r.display_name, r.login),
                               coalesce(o.display_name, o.login), v.legal_name_vi, i.legal_entity_id, e.letterhead_doc_id,
                               i.status, i.outcome, i.submitted_at, i.completed_at
                          from core.workflow_instance i
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                          join core.user_account r on r.tenant_id = i.tenant_id and r.id = i.requester_user_id
                          left join core.user_account o on o.tenant_id = i.tenant_id and o.id = i.on_behalf_of_user_id
                          left join core.legal_entity e on e.tenant_id = i.tenant_id and e.id = i.legal_entity_id
                          left join core.legal_entity_version v on v.tenant_id = e.tenant_id and v.legal_entity_id = e.id
                               and v.valid_during @> cast(i.submitted_at at time zone 'Asia/Ho_Chi_Minh' as date)
                         where i.tenant_id = :t and i.id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", instanceId)
                .query((rs, n) -> new Head(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        nz(rs.getString(4)), nz(rs.getString(5)), nz(rs.getString(6)), rs.getObject(7, UUID.class),
                        rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10), instant(rs, 11),
                        instant(rs, 12)))
                .optional().orElseThrow(() -> ApiException.notFound("Workflow instance", instanceId));
    }

    private Map<UUID, String> names(List<TrailEntry> trail) {
        Set<UUID> ids = new LinkedHashSet<>();
        trail.stream().map(TrailEntry::onBehalfOfUserId).filter(Objects::nonNull).forEach(ids::add);
        Map<UUID, String> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.sql("select id, coalesce(display_name, login) from core.user_account where tenant_id = :t and id in (:ids)")
                .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(ids))
                .query(rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return out;
    }

    /** File names of the attachments (the trail stores document ids). */
    private Map<UUID, String> attachmentNames(List<TrailEntry> trail) {
        Map<UUID, String> out = new LinkedHashMap<>();
        trail.stream().flatMap(e -> e.attachmentIds().stream()).distinct()
                .forEach(id -> documents.find(id).ifPresent(d -> out.put(id, d.versions().isEmpty() ? d.title()
                        : d.versions().getFirst().fileName())));
        return out;
    }

    private java.util.Optional<byte[]> letterhead(UUID documentId) {
        return documents.find(documentId).filter(d -> d.currentVersionNo() > 0)
                .map(d -> documents.content(documentId, d.currentVersionNo()));
    }

    private static String format(Instant at, DateTimeFormatter f) {
        return at == null ? "" : f.format(at);
    }

    private static String abbreviate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static Instant instant(java.sql.ResultSet rs, int column) throws java.sql.SQLException {
        var ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
