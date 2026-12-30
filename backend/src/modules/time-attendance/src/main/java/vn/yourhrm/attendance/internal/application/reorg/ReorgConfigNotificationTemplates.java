package vn.yourhrm.attendance.internal.application.reorg;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;

/**
 * ATT-P2C-07: template (in-app + e-mail, vi/en) of {@link ReorgConfigCheck}. Kept apart from the sender: Core's
 * template registry is built before its notification service, so a catalogue must not depend on the latter.
 */
@Component
public class ReorgConfigNotificationTemplates implements NotificationTemplateCatalogue {

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<Placeholder> ph = List.of(new Placeholder("packageCode", Kind.TEXT), new Placeholder("unitCode", Kind.TEXT),
                new Placeholder("unitName", Kind.TEXT), new Placeholder("fromDate", Kind.DATE),
                new Placeholder("throughDate", Kind.DATE), new Placeholder("missingVi", Kind.TEXT),
                new Placeholder("missingEn", Kind.TEXT));
        String subjectVi = "Tái cơ cấu {{packageCode}}: đơn vị {{unitCode}} chưa có cấu hình chấm công riêng";
        String bodyVi = "Gói tái cơ cấu hồi tố {{packageCode}} chuyển nhân viên sang đơn vị {{unitCode}} ({{unitName}}) "
                + "từ {{fromDate}} đến {{throughDate}}. Đơn vị cũ của họ có {{missingVi}} riêng, đơn vị mới thì chưa, "
                + "nên các ngày này đang tính theo cấu hình mặc định (nhóm nhân viên / pháp nhân). Hệ thống không tự "
                + "sao chép cấu hình: vui lòng kiểm tra, gán cấu hình cho đơn vị nếu cần rồi tính lại bảng công.";
        String subjectEn = "Reorganisation {{packageCode}}: unit {{unitCode}} has no attendance configuration of its own";
        String bodyEn = "The retroactive reorganisation {{packageCode}} moved employees to unit {{unitCode}} "
                + "({{unitName}}) from {{fromDate}} through {{throughDate}}. Their former unit had its own "
                + "{{missingEn}}, the new unit has none, so these days use the default configuration (employee group / "
                + "legal entity). Nothing was copied: please check, assign a configuration to the unit if needed and "
                + "recalculate the timesheets.";
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        out.add(new NotificationTemplateDefinition(ReorgConfigCheck.TEMPLATE, "WORKFLOW", false, "IN_APP", "vi-VN",
                subjectVi, bodyVi, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(ReorgConfigCheck.TEMPLATE, "WORKFLOW", false, "IN_APP", "en-US",
                subjectEn, bodyEn, "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(ReorgConfigCheck.TEMPLATE, "WORKFLOW", false, "EMAIL", "vi-VN",
                subjectVi, bodyVi + " {{deepLink}}", "TEXT", ph, false));
        out.add(new NotificationTemplateDefinition(ReorgConfigCheck.TEMPLATE, "WORKFLOW", false, "EMAIL", "en-US",
                subjectEn, bodyEn + " {{deepLink}}", "TEXT", ph, false));
        return out;
    }
}
