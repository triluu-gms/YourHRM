package vn.yourhrm.core.internal.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.internal.application.NotificationInboxService.Preview;
import vn.yourhrm.core.internal.application.NotificationPreferenceService;
import vn.yourhrm.core.internal.application.NotificationPreferenceService.CategoryUpdate;
import vn.yourhrm.core.internal.application.NotificationPreferenceService.DeliverySettings;
import vn.yourhrm.core.internal.application.NotificationPreferenceService.Preferences;
import vn.yourhrm.core.internal.application.NotificationTemplateOverrideService;
import vn.yourhrm.core.internal.application.NotificationTemplateOverrideService.Entry;
import vn.yourhrm.core.internal.application.NotificationTemplateOverrideService.OverrideCommand;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Notification configuration (Dev3 core-p2): tenant overrides of the VI/EN templates (BR-CORE-071) and the caller's
 * own channel preferences, quiet hours, digest and fallback channel (BR-CORE-072/073).
 */
@RestController
@RequestMapping("/api/v1/core")
class NotificationConfigController {

    private final NotificationTemplateOverrideService overrides;
    private final NotificationPreferenceService preferences;

    NotificationConfigController(NotificationTemplateOverrideService overrides,
            NotificationPreferenceService preferences) {
        this.overrides = overrides;
        this.preferences = preferences;
    }

    record OverrideRequest(String subject, @NotBlank String body, String bodyFormat) {
    }

    record DraftPreviewRequest(String subject, @NotBlank String body, String bodyFormat, Map<String, Object> sample,
            String deepLink) {
    }

    record PreferencesRequest(List<CategoryUpdate> categories, DeliverySettings settings) {
    }

    // ------------------------------------------------------------------------------------ template overrides

    @GetMapping("/notification-template-overrides")
    @RequiresPermission(value = CorePermissions.NOTIFICATION_TEMPLATE_VIEW, tenantWide = true)
    public List<Entry> list(@RequestParam(name = "eventCode", required = false) String eventCode) {
        return overrides.list(eventCode);
    }

    @PutMapping("/notification-template-overrides/{eventCode}/{channel}/{locale}")
    @RequiresPermission(value = CorePermissions.NOTIFICATION_TEMPLATE_MANAGE, tenantWide = true)
    public Entry save(@PathVariable String eventCode, @PathVariable String channel, @PathVariable String locale,
            @Valid @RequestBody OverrideRequest req) {
        return overrides.save(eventCode, channel, locale,
                new OverrideCommand(req.subject(), req.body(), req.bodyFormat()));
    }

    @DeleteMapping("/notification-template-overrides/{eventCode}/{channel}/{locale}")
    @RequiresPermission(value = CorePermissions.NOTIFICATION_TEMPLATE_MANAGE, tenantWide = true)
    public Entry revert(@PathVariable String eventCode, @PathVariable String channel, @PathVariable String locale) {
        return overrides.revert(eventCode, channel, locale);
    }

    @PostMapping("/notification-template-overrides/{eventCode}/{channel}/{locale}/preview")
    @RequiresPermission(value = CorePermissions.NOTIFICATION_TEMPLATE_VIEW, tenantWide = true)
    public Preview previewDraft(@PathVariable String eventCode, @PathVariable String channel,
            @PathVariable String locale, @Valid @RequestBody DraftPreviewRequest req) {
        return overrides.previewDraft(eventCode, channel, locale,
                new OverrideCommand(req.subject(), req.body(), req.bodyFormat()), req.sample(), req.deepLink());
    }

    // ------------------------------------------------------------------------------------ my preferences

    @GetMapping("/me/notification-preferences")
    @PublicEndpoint(reason = "Every user manages their own notification preferences")
    public Preferences mine() {
        return preferences.mine();
    }

    @PutMapping("/me/notification-preferences")
    @PublicEndpoint(reason = "Every user manages their own notification preferences")
    public Preferences update(@RequestBody PreferencesRequest req) {
        return preferences.update(req.categories(), req.settings());
    }
}
