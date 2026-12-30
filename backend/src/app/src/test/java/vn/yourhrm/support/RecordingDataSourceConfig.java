package vn.yourhrm.support;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import vn.yourhrm.core.internal.application.PermissionCatalogueRegistrar;
import vn.yourhrm.core.internal.application.ProcessTypeRegistrar;
import vn.yourhrm.core.internal.application.SettingRegistrar;

/** Test-only beans: the {@link StatementRecorder} DataSource wrapper, stand-ins of the SaaS ports (plan limits, entitlements, legal
 * pack, support grants, e-mail, object storage, key service, subject keys, go-live locks), pretend module catalogues and the
 * {@link RecordedEvents} event recorder. */
@TestConfiguration(proxyBeanMethods = false)
public class RecordingDataSourceConfig {

    @Bean
    static BeanPostProcessor statementRecorder() {
        return StatementRecorder.postProcessor();
    }

    @Bean
    TestBusProbe busProbe() {
        return new TestBusProbe();
    }

    @Bean
    TestCustomFieldTargets testCustomFieldTargets() {
        return new TestCustomFieldTargets();
    }

    @Bean
    FlakyRetiredReferences flakyRetiredReferences() {
        return new FlakyRetiredReferences();
    }

    @Bean
    TestTenantLimits tenantLimits() {
        return new TestTenantLimits();
    }

    @Bean
    RecordingTrialSampleData trialSampleData() {
        return new RecordingTrialSampleData();
    }

    @Bean
    TestEntitlements entitlements() {
        return new TestEntitlements();
    }

    @Bean
    TestLegalParameters legalParameters() {
        return new TestLegalParameters();
    }

    @Bean
    TestSupportGrants supportGrants() {
        return new TestSupportGrants();
    }

    @Bean
    TestProcessTypes testProcessTypes() {
        return new TestProcessTypes();
    }

    @Bean
    TestEmailAdapter emailAdapter() {
        return new TestEmailAdapter();
    }

    @Bean
    TestNotificationTemplates testNotificationTemplates() {
        return new TestNotificationTemplates();
    }

    @Bean
    TestSettings testSettings() {
        return new TestSettings();
    }

    @Bean
    TestObjectStorage objectStorage() {
        return new TestObjectStorage();
    }

    @Bean
    TestESignatureProvider esignatureProvider() {
        return new TestESignatureProvider();
    }

    @Bean
    TestDataKeys dataKeys() {
        return new TestDataKeys();
    }

    @Bean
    TestSubjectKeys subjectKeys() {
        return new TestSubjectKeys();
    }

    @Bean
    TestOpeningBalanceLocks openingBalanceLocks() {
        return new TestOpeningBalanceLocks();
    }

    @Bean
    TestHrDocuments testHrDocuments() {
        return new TestHrDocuments();
    }

    @Bean
    TestBalanceImport testBalanceImport() {
        return new TestBalanceImport();
    }

    @Bean
    TestReleaseJob testReleaseJob(PermissionCatalogueRegistrar permissions, ProcessTypeRegistrar processTypes,
            SettingRegistrar settings) {
        return new TestReleaseJob(permissions, processTypes, settings);
    }

    // Dev2 ppl-p2: fake connectors of the People phase-2 ports (VNeID, e-signature)
    @Bean
    TestVneidConnector testVneidConnector() {
        return new TestVneidConnector();
    }

    // R2-Dev4 (PPL-P2C-11/13): stubbable hand-off pull over Recruitment's adapter
    @Bean
    @org.springframework.context.annotation.Primary
    TestHireHandoffSource testHireHandoffSource(
            org.springframework.beans.factory.ObjectProvider<vn.yourhrm.people.api.HireHandoffSource> all) {
        return new TestHireHandoffSource(all);
    }

    // PAY-P2C-06: Payroll now implements IncomeConfirmationSource; the fake stays primary so the letter ITs keep their
    // fixed amounts (PeopleIncomeSourceIT reads Payroll's bean directly)
    @Bean
    @org.springframework.context.annotation.Primary
    TestIncomeSource testIncomeSource() {
        return new TestIncomeSource();
    }

    @Bean
    TestNationalContractRegistry testNationalContractRegistry() {
        return new TestNationalContractRegistry();
    }

    @Bean
    RecordedEvents recordedEvents() {
        return new RecordedEvents();
    }
}
