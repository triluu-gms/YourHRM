package vn.yourhrm.people.internal.application.preboarding;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleStep;

/** Daily step of the pre-hire portal: expire the links (BR-PPL-061). */
@Configuration(proxyBeanMethods = false)
class PreboardingSteps {

    @Bean
    LifecycleStep preboardingExpiryStep(PreHireService preboarding) {
        return LifecycleStep.of("preboardingExpiry", 5, preboarding::expire);
    }
}
