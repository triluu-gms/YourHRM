package vn.yourhrm.saas.internal.web.messaging;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider.Descriptor;
import vn.yourhrm.saas.internal.application.messaging.MessagingService;
import vn.yourhrm.saas.internal.application.messaging.MessagingService.ChannelChange;
import vn.yourhrm.saas.internal.application.messaging.MessagingService.ChannelView;
import vn.yourhrm.saas.internal.application.messaging.MessagingService.DeviceView;
import vn.yourhrm.saas.internal.application.messaging.MessagingService.MessageView;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.OptOut;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/**
 * Messaging channels SMS brandname, Zalo ZNS and push (BR-SAAS-066): the Tenant Admin's channel settings and
 * delivery log, and each user's own opt-outs and push devices.
 */
@RestController
@RequestMapping("/api/v1/saas/messaging")
class MessagingController {

    record DeviceRequest(String platform, String token) {
    }

    /**
     * What a browser needs to subscribe to Web Push (SAAS-P2C-12): the server's public VAPID key (configuration
     * {@code yhrm.saas.web-push.vapid-public-key}; empty = Web Push off) and whether the tenant's PUSH channel is on.
     * The subscription is then registered as a WEB push device; the push carries a generic text only (D-dev4-09).
     */
    record WebPushConfig(boolean enabled, String publicKey, boolean channelEnabled) {
    }

    private final MessagingService messaging;
    private final String vapidPublicKey;

    MessagingController(MessagingService messaging,
            @Value("${yhrm.saas.web-push.vapid-public-key:}") String vapidPublicKey) {
        this.messaging = messaging;
        this.vapidPublicKey = vapidPublicKey == null ? "" : vapidPublicKey.strip();
    }

    @GetMapping("/providers")
    @RequiresPermission(SaasPermissions.MESSAGING_CHANNEL_VIEW)
    public List<Descriptor> providers() {
        return messaging.providers();
    }

    @GetMapping("/channels")
    @RequiresPermission(SaasPermissions.MESSAGING_CHANNEL_VIEW)
    public List<ChannelView> channels() {
        return messaging.channels();
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/channels/{channel}")
    @RequiresPermission(SaasPermissions.MESSAGING_CHANNEL_UPDATE)
    public ChannelView update(@PathVariable String channel, @RequestBody ChannelChange body) {
        return messaging.updateChannel(channel, body);
    }

    /** Credentials go in, never out. */
    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/channels/{channel}/credentials")
    @RequiresPermission(SaasPermissions.MESSAGING_CHANNEL_UPDATE)
    public ChannelView credentials(@PathVariable String channel, @RequestBody Map<String, String> body) {
        return messaging.setCredentials(channel, body);
    }

    @GetMapping("/messages")
    @RequiresPermission(SaasPermissions.MESSAGING_CHANNEL_VIEW)
    public List<MessageView> messages(@RequestParam(required = false) String channel,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit) {
        return messaging.messages(channel, status, limit);
    }

    @GetMapping("/me/opt-outs")
    @PublicEndpoint(reason = "A signed-in user reads their own messaging opt-outs")
    public List<OptOut> myOptOuts() {
        return messaging.myOptOuts();
    }

    @PutMapping("/me/opt-outs")
    @PublicEndpoint(reason = "A signed-in user chooses their own messaging opt-outs (non-mandatory categories)")
    public List<OptOut> replaceMyOptOuts(@RequestBody List<OptOut> body) {
        return messaging.replaceMyOptOuts(body);
    }

    @GetMapping("/me/web-push")
    @PublicEndpoint(reason = "A signed-in user reads the public Web Push key to subscribe their browser")
    public WebPushConfig webPush() {
        boolean on = !vapidPublicKey.isEmpty();
        return new WebPushConfig(on, on ? vapidPublicKey : null, messaging.channelEnabled("PUSH"));
    }

    @GetMapping("/me/push-devices")
    @PublicEndpoint(reason = "A signed-in user lists their own push devices")
    public List<DeviceView> myDevices() {
        return messaging.myDevices();
    }

    @PostMapping("/me/push-devices")
    @ResponseStatus(HttpStatus.CREATED)
    @PublicEndpoint(reason = "A signed-in user registers their own device for push notifications")
    public DeviceView registerDevice(@RequestBody DeviceRequest body) {
        return messaging.registerDevice(body == null ? null : body.platform(), body == null ? null : body.token());
    }

    @DeleteMapping("/me/push-devices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PublicEndpoint(reason = "A signed-in user removes their own push device")
    public void revokeDevice(@PathVariable UUID id) {
        messaging.revokeDevice(id);
    }
}
