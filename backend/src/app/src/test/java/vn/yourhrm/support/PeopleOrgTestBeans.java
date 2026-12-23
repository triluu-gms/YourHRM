package vn.yourhrm.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Dev1 ppl-p2: fakes of the Core P2 ports People uses until Core P2 is integrated (PPL-INTEGRATE): reorg
 * packages (BR-PPL-039) and approval delegations (BR-PPL-122). Positions run on Core's real API (BR-PPL-038).
 */
@TestConfiguration(proxyBeanMethods = false)
public class PeopleOrgTestBeans {

    @Bean
    TestReorgPackageSource testReorgPackageSource() {
        return new TestReorgPackageSource();
    }

    @Bean
    TestApprovalDelegations testApprovalDelegations() {
        return new TestApprovalDelegations();
    }
}
