package vn.yourhrm.saas.internal.infra.billing;

import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.SignupTextMessages;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider;

/**
 * The sign-up phone code (D-dev1-15) through an SMS provider of the messaging slice (BR-SAAS-066). Sign-up happens
 * before there is a tenant, so the tenant channels do not apply: the platform sends as itself, with its own registered
 * brandname and account ({@code yhrm.saas.signup.sms-*}, secrets from the environment). Only an SMS provider hosted in
 * Vietnam is accepted (the number is personal data, D-dev4-09); the text is transactional (the code only, D-dev4-10).
 * Enabled by {@code yhrm.saas.signup.sms=provider}; the dev stand-in otherwise.
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.signup.sms", havingValue = "provider")
class ProviderSignupTextMessages implements SignupTextMessages {

    private static final Logger log = LoggerFactory.getLogger(ProviderSignupTextMessages.class);

    private final MessagingProvider provider;
    private final String brandname;
    private final Map<String, String> credentials;

    ProviderSignupTextMessages(List<MessagingProvider> providers, Environment env,
            @Value("${yhrm.saas.signup.sms-provider:}") String code,
            @Value("${yhrm.saas.signup.sms-brandname:}") String brandname) {
        this.provider = providers.stream().filter(p -> p.descriptor().code().equals(code)).findFirst()
                .orElseThrow(() -> new IllegalStateException("yhrm.saas.signup.sms-provider: no messaging provider '"
                        + code + "'"));
        MessagingProvider.Descriptor d = provider.descriptor();
        if (!"SMS".equals(d.channel()) || !"VN".equals(d.dataResidency())) {
            throw new IllegalStateException("yhrm.saas.signup.sms-provider: '" + code
                    + "' must be an SMS provider hosted in Vietnam");
        }
        if (brandname == null || brandname.isBlank()) {
            throw new IllegalStateException("yhrm.saas.signup.sms-brandname is required");
        }
        this.brandname = brandname.strip();
        this.credentials = Map.copyOf(Binder.get(env)
                .bind("yhrm.saas.signup.sms-credentials", Bindable.mapOf(String.class, String.class))
                .orElse(Map.of()));
        for (var f : d.credentialFields()) {
            if (f.required() && !credentials.containsKey(f.name())) {
                throw new IllegalStateException("yhrm.saas.signup.sms-credentials." + f.name() + " is required");
            }
        }
    }

    @Override
    public void send(String phone, String text) {
        String id = provider.send(new MessagingProvider.Outgoing(phone, brandname, null, text, null, credentials));
        log.info("Sign-up SMS sent through {} ({}): to {}***", provider.descriptor().code(), id,
                phone.length() > 4 ? phone.substring(0, 4) : "");
    }
}
