package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.ApprovalChannelAdapter;

/**
 * Which approval channels a tenant has (BR-CORE-059): WEB always (responsive, NFR-CORE-012), EMAIL_LINK when signed
 * links are on, and each deployed {@link ApprovalChannelAdapter} (Zalo, mobile) that is switched on by
 * {@code yhrm.core.workflow.channels.<channel>.enabled} and available for the tenant.
 */
@Component
public class ApprovalChannelGate {

    private final ObjectProvider<ApprovalChannelAdapter> adapters;
    private final WorkflowActionLinks links;
    private final Environment env;

    public ApprovalChannelGate(ObjectProvider<ApprovalChannelAdapter> adapters, WorkflowActionLinks links,
            Environment env) {
        this.adapters = adapters;
        this.links = links;
        this.env = env;
    }

    /** The adapters usable for the tenant now. */
    public List<ApprovalChannelAdapter> adaptersFor(UUID tenantId) {
        List<ApprovalChannelAdapter> out = new ArrayList<>();
        adapters.orderedStream().forEach(a -> {
            boolean on = env.getProperty("yhrm.core.workflow.channels." + a.channel().toLowerCase() + ".enabled",
                    Boolean.class, false);
            if (on && a.available(tenantId)) {
                out.add(a);
            }
        });
        return out;
    }

    /** The channels of the tenant, for the UI. */
    public List<String> channels(UUID tenantId) {
        List<String> out = new ArrayList<>(List.of("WEB"));
        if (links.enabled()) {
            out.add("EMAIL_LINK");
        }
        adaptersFor(tenantId).forEach(a -> out.add(a.channel()));
        return out;
    }
}
