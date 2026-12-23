package vn.yourhrm.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Dev1 ppl-p2: fakes of the Core P2 ports People uses until Core P2 is integrated (PPL-INTEGRATE): approval
 * delegations (BR-PPL-122). Positions (BR-PPL-038) and reorg packages (BR-PPL-039) run on Core's real API.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PeopleOrgTestBeans {

    @Bean
    TestApprovalDelegations testApprovalDelegations() {
        return new TestApprovalDelegations();
    }
}
