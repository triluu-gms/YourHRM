package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;

/**
 * The platform's own secrets left out of the full tenant export (SAAS-P2C-02): provider credentials of webhooks,
 * integrations and messaging channels, and push-device tokens with their hash (text); the in-flight content of a
 * message and the input of a running integration (erased when final: staging). {@code *_bidx} columns
 * ({@code api_client.secret_bidx}, {@code api_access_token.token_bidx}) are excluded without declaration.
 */
@Component
class SaasExportExclusions implements TenantExportExclusions {

    @Override
    public Map<String, TenantExportExclusion> excludedColumns() {
        return Map.of(
                "saas.webhook_subscription.secret_enc", TenantExportExclusion.SECURITY_SECRET,
                "saas.integration_connection.credentials_enc", TenantExportExclusion.SECURITY_SECRET,
                "saas.messaging_channel.credentials_enc", TenantExportExclusion.SECURITY_SECRET,
                "saas.push_device.token_enc", TenantExportExclusion.SECURITY_SECRET,
                "saas.push_device.token_hash", TenantExportExclusion.SECURITY_SECRET,
                // erased once the message is final / the run finished: only in-flight rows hold them
                "saas.message.content_enc", TenantExportExclusion.TRANSIENT_STAGING,
                "saas.integration_run.input_enc", TenantExportExclusion.TRANSIENT_STAGING);
    }
}
