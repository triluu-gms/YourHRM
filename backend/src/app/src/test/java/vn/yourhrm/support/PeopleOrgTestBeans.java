package vn.yourhrm.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Dev1 ppl-p2: fakes of the Core P2 ports People uses until Core P2 is integrated (PPL-INTEGRATE): positions
 * (BR-PPL-038), reorg packages (BR-PPL-039) and approval delegations (BR-PPL-122).
 */
@TestConfiguration(proxyBeanMethods = false)
public class PeopleOrgTestBeans {

    @Bean
    TestPositionDirectory testPositionDirectory() {
        return new TestPositionDirectory();
    }

    @Bean
    TestReorgPackageSource testReorgPackageSource() {
        return new TestReorgPackageSource();
    }

    @Bean
    TestApprovalDelegations testApprovalDelegations() {
        return new TestApprovalDelegations();
    }
}
