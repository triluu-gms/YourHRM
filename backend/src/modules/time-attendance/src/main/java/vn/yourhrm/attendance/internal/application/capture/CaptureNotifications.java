package vn.yourhrm.attendance.internal.application.capture;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.core.api.NotificationTemplateCatalogue;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder;
import vn.yourhrm.core.api.NotificationTemplateDefinition.Placeholder.Kind;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;

/** Notifications of online time capture (Dev2 ta-p2), in-app and e-mail, vi / en. */
@Component
public class CaptureNotifications implements NotificationTemplateCatalogue {

    private static final Logger log = LoggerFactory.getLogger(CaptureNotifications.class);

    /** To the holders of {@code att.device.update} of the device's legal entity / location: clock drift (BR-ATT-026). */
    public static final String CLOCK_DRIFT = "att.DeviceClockDrift";

    private static final Placeholder DEVICE = new Placeholder("deviceCode", Kind.TEXT);
    private static final Placeholder MINUTES = new Placeholder("minutes", Kind.NUMBER);

    private final ObjectProvider<Notifications> notifications;

    public CaptureNotifications(ObjectProvider<Notifications> notifications) {
        this.notifications = notifications;
    }

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<NotificationTemplateDefinition> templates() {
        List<NotificationTemplateDefinition> out = new ArrayList<>();
        String sVi = "Đồng hồ máy chấm công {{deviceCode}} lệch {{minutes}} phút";
        String bVi = "Đồng hồ của máy chấm công {{deviceCode}} lệch khoảng {{minutes}} phút so với giờ hệ thống. "
                + "Vui lòng chỉnh lại giờ trên máy hoặc bật hiệu chỉnh giờ cho thiết bị.";
        String sEn = "Device {{deviceCode}} clock is {{minutes}} minutes off";
        String bEn = "The clock of device {{deviceCode}} differs from the system time by about {{minutes}} minutes. "
                + "Please set the device clock or turn on clock correction for the device.";
        for (String channel : List.of("IN_APP", "EMAIL")) {
            String suffix = "EMAIL".equals(channel) ? " {{deepLink}}" : "";
            out.add(new NotificationTemplateDefinition(CLOCK_DRIFT, "REMINDER", false, channel, "vi-VN", sVi,
                    bVi + suffix, "TEXT", List.of(DEVICE, MINUTES), false));
            out.add(new NotificationTemplateDefinition(CLOCK_DRIFT, "REMINDER", false, channel, "en-US", sEn,
                    bEn + suffix, "TEXT", List.of(DEVICE, MINUTES), false));
        }
        return out;
    }

    /** Best effort: a failed notification never fails the batch. */
    void clockDrift(UUID deviceId, String deviceCode, UUID legalEntityId, UUID locationId, int offsetSeconds) {
        Notifications n = notifications.getIfAvailable();
        if (n == null) {
            return;
        }
        AuthorizationTarget target = locationId != null ? new AuthorizationTarget.Location(locationId)
                : new AuthorizationTarget.LegalEntity(legalEntityId);
        try {
            n.send(new SendRequest(CLOCK_DRIFT, "att",
                    new Recipients(null, List.of(Audience.permission(AttendancePermissions.DEVICE_UPDATE, target))),
                    Map.of("deviceCode", deviceCode, "minutes", String.valueOf(Math.abs(offsetSeconds) / 60)),
                    "att.device", deviceId, "/attendance/devices/" + deviceId + "/connector",
                    "att-clock-drift:" + deviceId, null));
        } catch (RuntimeException e) {
            log.warn("Clock drift notification of device {} not sent: {}", deviceId, e.getMessage());
        }
    }
}
