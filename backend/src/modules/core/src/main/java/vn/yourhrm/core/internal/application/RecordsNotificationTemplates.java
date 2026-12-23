package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * Core notification events of the audit, retention, e-signature and master-data areas (Dev4 core-p2): a broken audit
 * chain (US-CORE-092), a master-data release with the tenant's references to retired values (BR-CORE-087) and the end
 * of an e-signature request (BR-CORE-103). Texts carry names, counts and a deep link only (BR-CORE-074).
 */
@Component
public class RecordsNotificationTemplates implements NotificationTemplateCatalogue {

    /** The scheduled verification found breaks in the tenant's audit chain; sent to holders of core.audit.view. */
    public static final String AUDIT_CHAIN_BROKEN = "core.AuditChainBroken";
    /** A global master-data release was distributed (BR-CORE-087); sent to holders of core.master_data_release.view. */
    public static final String MASTER_DATA_RELEASED = "core.MasterDataReleaseNotice";
    /** An e-signature request reached an end state (signed, declined, expired, failed); sent to its requester. */
    public static final String ESIGN_FINISHED = "core.ESignFinished";

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        add(out, "SECURITY", AUDIT_CHAIN_BROKEN, List.of(new Placeholder("breakCount", Kind.NUMBER),
                        new Placeholder("anchorMismatchCount", Kind.NUMBER)),
                "Cảnh báo: chuỗi nhật ký kiểm toán bị đứt",
                "Lần kiểm tra chuỗi nhật ký kiểm toán phát hiện {{breakCount}} chỗ đứt và {{anchorMismatchCount}} mốc neo không khớp.",
                "Xem báo cáo kiểm tra: {{deepLink}}",
                "Alert: the audit chain is broken",
                "The audit chain verification found {{breakCount}} breaks and {{anchorMismatchCount}} anchor mismatches.",
                "View the verification report: {{deepLink}}");
        add(out, "SYSTEM", MASTER_DATA_RELEASED, List.of(new Placeholder("releaseNo", Kind.NUMBER),
                        new Placeholder("title", Kind.TEXT), new Placeholder("effectiveDate", Kind.DATE),
                        new Placeholder("retiredReferences", Kind.NUMBER)),
                "Cập nhật dữ liệu danh mục: {{title}}",
                "Bản phát hành danh mục số {{releaseNo}} ({{title}}) có hiệu lực từ {{effectiveDate}}. Dữ liệu của bạn có {{retiredReferences}} tham chiếu tới giá trị đã ngừng sử dụng.",
                "Xem thay đổi: {{deepLink}}",
                "Master data update: {{title}}",
                "Master data release {{releaseNo}} ({{title}}) is effective from {{effectiveDate}}. Your data has {{retiredReferences}} references to retired values.",
                "View the changes: {{deepLink}}");
        add(out, "SYSTEM", ESIGN_FINISHED, List.of(new Placeholder("title", Kind.TEXT),
                        new Placeholder("status", Kind.TEXT)),
                "Ký điện tử: {{title}} – {{status}}",
                "Yêu cầu ký điện tử văn bản {{title}} đã kết thúc: {{status}}.",
                "Xem văn bản: {{deepLink}}",
                "E-signature: {{title}} – {{status}}",
                "The e-signature request for {{title}} has ended: {{status}}.",
                "View the document: {{deepLink}}");
        return out;
    }

    private static void add(List<NotificationTemplateDefinition> out, String category, String event,
            List<Placeholder> placeholders,
            String subjectVi, String bodyVi, String linkVi, String subjectEn, String bodyEn, String linkEn) {
        out.add(new NotificationTemplateDefinition(event, category, true, "IN_APP", "vi-VN", subjectVi, bodyVi, "TEXT",
                placeholders, false));
        out.add(new NotificationTemplateDefinition(event, category, true, "IN_APP", "en-US", subjectEn, bodyEn, "TEXT",
                placeholders, false));
        out.add(new NotificationTemplateDefinition(event, category, true, "EMAIL", "vi-VN", subjectVi,
                bodyVi + "\n\n" + linkVi, "TEXT", placeholders, false));
        out.add(new NotificationTemplateDefinition(event, category, true, "EMAIL", "en-US", subjectEn,
                bodyEn + "\n\n" + linkEn, "TEXT", placeholders, false));
    }
}
