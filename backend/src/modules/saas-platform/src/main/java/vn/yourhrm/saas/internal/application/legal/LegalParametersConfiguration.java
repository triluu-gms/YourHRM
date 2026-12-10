package vn.yourhrm.saas.internal.application.legal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * Registers the database-backed {@link LegalParameters}. {@code yhrm.saas.lps.enabled=false} leaves the bean out so
 * a stand-in can take its place: the {@code dev} profile's {@code DevLegalParameters} (until the dev stack carries a
 * published pack) and the integration tests' {@code TestLegalParameters}.
 */
@Configuration(proxyBeanMethods = false)
class LegalParametersConfiguration {

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.lps.enabled", havingValue = "true", matchIfMissing = true)
    LegalParameters saasLegalParameters(LegalParameterResolver resolver) {
        return new SaasLegalParameters(resolver);
    }
}
