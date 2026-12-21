package vn.yourhrm.saas.internal.web.messaging;

import java.util.List;
import java.util.Map;
import java.util.UUID;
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

    private final MessagingService messaging;

    MessagingController(MessagingService messaging) {
        this.messaging = messaging;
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
