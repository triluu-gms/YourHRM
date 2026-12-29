package vn.yourhrm.saas.internal.application.whitelabel;

import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Platform side of white-label and custom domains (BR-SAAS-029/030), {@code yhrm.saas.white-label.*}:
 * <ul>
 *   <li>{@code base-domain}: default tenant hosts are {@code <slug>.<base-domain>} (wildcard certificate of the edge);</li>
 *   <li>{@code edge-cname}: the CNAME target a custom host name must point to;</li>
 *   <li>{@code spf-include}: the SPF include of the platform relay a sender domain must list;</li>
 *   <li>{@code dkim-selector} / {@code dkim-target}: the selector the relay signs with for tenant domains and the
 *       platform record the tenant's {@code <selector>._domainkey.<domain>} CNAME must point to;</li>
 *   <li>{@code cert-renew-days}: a served certificate closer to expiry than this is EXPIRING.</li>
 * </ul>
 */
@Component
public class WhiteLabelSettings {

    /** Feature keys (add-ons of the Enterprise plan). */
    public static final String WHITE_LABEL = "addon.white_label";
    public static final String CUSTOM_DOMAIN = "addon.custom_domain";

    /** The ownership TXT record lives at {@code _yourhrm-verify.<name>} and holds {@code yourhrm-verify=<token>}. */
    public static final String VERIFY_LABEL = "_yourhrm-verify";
    public static final String VERIFY_PREFIX = "yourhrm-verify=";

    private final String baseDomain;
    private final String edgeCname;
    private final String spfInclude;
    private final String dkimSelector;
    private final String dkimTarget;
    private final int certRenewDays;

    public WhiteLabelSettings(@Value("${yhrm.saas.white-label.base-domain:yourhrm.vn}") String baseDomain,
            @Value("${yhrm.saas.white-label.edge-cname:edge.yourhrm.vn}") String edgeCname,
            @Value("${yhrm.saas.white-label.spf-include:_spf.yourhrm.vn}") String spfInclude,
            @Value("${yhrm.saas.white-label.dkim-selector:yhrm1}") String dkimSelector,
            @Value("${yhrm.saas.white-label.dkim-target:yhrm1._domainkey.yourhrm.vn}") String dkimTarget,
            @Value("${yhrm.saas.white-label.cert-renew-days:14}") int certRenewDays) {
        this.baseDomain = host(baseDomain);
        this.edgeCname = host(edgeCname);
        this.spfInclude = spfInclude.strip().toLowerCase(Locale.ROOT);
        this.dkimSelector = dkimSelector.strip().toLowerCase(Locale.ROOT);
        this.dkimTarget = host(dkimTarget);
        this.certRenewDays = certRenewDays;
    }

    public String baseDomain() {
        return baseDomain;
    }

    public String edgeCname() {
        return edgeCname;
    }

    public String spfInclude() {
        return spfInclude;
    }

    public String dkimSelector() {
        return dkimSelector;
    }

    public String dkimTarget() {
        return dkimTarget;
    }

    public int certRenewDays() {
        return certRenewDays;
    }

    /** Lower case, no trailing dot, no port. */
    public static String host(String raw) {
        if (raw == null) {
            return null;
        }
        String h = raw.strip().toLowerCase(Locale.ROOT);
        int colon = h.indexOf(':');
        if (colon >= 0) {
            h = h.substring(0, colon);
        }
        return h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
    }
}
