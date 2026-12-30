package vn.yourhrm.saas.internal.web.integration;

import java.util.List;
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
import vn.yourhrm.saas.internal.application.integration.WebhookService;
import vn.yourhrm.saas.internal.application.integration.WebhookService.Change;
import vn.yourhrm.saas.internal.application.integration.WebhookService.DeliveryDetail;
import vn.yourhrm.saas.internal.application.integration.WebhookService.Issued;
import vn.yourhrm.saas.internal.application.integration.WebhookService.NewSubscription;
import vn.yourhrm.saas.internal.domain.integration.WebhookEvents;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Delivery;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Subscription;
import vn.yourhrm.shared.auth.api.BlockedDuringImpersonation;
import vn.yourhrm.shared.auth.api.RequiresPermission;

/** Tenant Admin screen of the webhooks (BR-SAAS-058): subscriptions, delivery log, dead-letter list, replay, test. */
@RestController
@RequestMapping("/api/v1/saas/webhooks")
class WebhookController {

    private final WebhookService webhooks;

    WebhookController(WebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @GetMapping("/event-types")
    @RequiresPermission(SaasPermissions.WEBHOOK_VIEW)
    public List<WebhookEvents.EventType> eventTypes() {
        return webhooks.eventTypes();
    }

    @GetMapping
    @RequiresPermission(SaasPermissions.WEBHOOK_VIEW)
    public List<Subscription> list() {
        return webhooks.list(null);
    }

    @GetMapping("/{id}")
    @RequiresPermission(SaasPermissions.WEBHOOK_VIEW)
    public Subscription get(@PathVariable UUID id) {
        return webhooks.get(id, null);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public Issued create(@RequestBody NewSubscription body) {
        return webhooks.create(body, null);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PutMapping("/{id}")
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public Subscription update(@PathVariable UUID id, @RequestBody Change body) {
        return webhooks.update(id, body, null);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/{id}/rotate-secret")
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public Issued rotate(@PathVariable UUID id) {
        return webhooks.rotateSecret(id, null);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public void delete(@PathVariable UUID id) {
        webhooks.delete(id, null);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/{id}/test")
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public Delivery test(@PathVariable UUID id) {
        return webhooks.test(id);
    }

    /** The delivery log; {@code status=DEAD} is the dead-letter list. */
    @GetMapping("/deliveries")
    @RequiresPermission(SaasPermissions.WEBHOOK_VIEW)
    public List<Delivery> deliveries(@RequestParam(required = false) UUID subscriptionId,
            @RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit) {
        return webhooks.deliveries(subscriptionId, status, limit);
    }

    @GetMapping("/deliveries/{deliveryId}")
    @RequiresPermission(SaasPermissions.WEBHOOK_VIEW)
    public DeliveryDetail delivery(@PathVariable UUID deliveryId) {
        return webhooks.delivery(deliveryId);
    }

    @BlockedDuringImpersonation("CREDENTIAL")
    @PostMapping("/deliveries/{deliveryId}/replay")
    @RequiresPermission(SaasPermissions.WEBHOOK_UPDATE)
    public Delivery replay(@PathVariable UUID deliveryId) {
        return webhooks.replay(deliveryId);
    }
}
