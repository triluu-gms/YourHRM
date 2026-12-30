package vn.yourhrm.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Base of all integration tests: one Spring context (cached across test classes) against the
 * Testcontainers PostgreSQL with the DDL baseline, connected as yhrm_app_core (and yhrm_app_hr for People). JWTs are built with
 * spring-security-test ({@code jwt()}), so no Keycloak is needed; claims are {@code sub} = identity id
 * and {@code tenant_id}.
 */
@SpringBootTest(properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=",
        "spring.security.oauth2.resourceserver.jwt.jwk-set-uri=http://localhost:1/unused-in-tests",
        "spring.datasource.hikari.maximum-pool-size=5",
        "yhrm.people.datasource.maximum-pool-size=5",
        "yhrm.attendance.datasource.maximum-pool-size=3",
        "yhrm.payroll.datasource.maximum-pool-size=3",
        "yhrm.payroll.pit-sign.adapter=fake",
        "yhrm.recruitment.datasource.maximum-pool-size=2",
        "yhrm.recruitment.captcha.adapter=stub",
        "yhrm.saas.datasource.maximum-pool-size=3",
        "yhrm.saas.lps.enabled=false",
        "yhrm.saas.entitlements.enabled=false",
        "yhrm.saas.entitlements.ttl=0s",
        "yhrm.saas.maintenance.enabled=false",
        "yhrm.saas.platform-datasource.maximum-pool-size=2",
        "yhrm.saas.relay-datasource.maximum-pool-size=2",
        "yhrm.bus.enabled=false",
        "yhrm.bus.max-attempts=3",
        "yhrm.bus.backoff=0s",
        "yhrm.platform.jwt.issuer-uri=" + IntegrationTest.OPERATOR_ISSUER,
        "yhrm.attendance.jobs.enabled=false",
        "yhrm.core.jobs.enabled=false",
        "yhrm.people.jobs.enabled=false",
        "yhrm.authz.cache-ttl=60s",
        "yhrm.saas.identity.provider=in-memory",
        "yhrm.saas.golive.locks.enabled=false",
        "yhrm.saas.mail.enabled=false",
        "yhrm.saas.scheduler.enabled=false",
        // one configured toggle, so an operator flag can override it and go back to it (FeatureFlagIT, D-dev3-02)
        "yhrm.saas.toggles.definitions[core.it_configured].module=core",
        "yhrm.saas.toggles.definitions[core.it_configured].description-vi=Toggle cấu hình (test)",
        "yhrm.saas.toggles.definitions[core.it_configured].description-en=Configured toggle (test)",
        "yhrm.saas.lifecycle.enabled=false",
        "yhrm.saas.webhooks.allow-insecure=true",
        "yhrm.saas.white-label.network=in-memory",
        "yhrm.saas.white-label.recheck.enabled=false"
})
@AutoConfigureMockMvc
@Import(RecordingDataSourceConfig.class)
public abstract class IntegrationTest {

    protected static final JdbcTemplate ADMIN = PostgresTestDatabase.admin();
    protected static final TestFixtures FIX = new TestFixtures(ADMIN);

    @Autowired
    protected MockMvc mvc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PostgresTestDatabase::jdbcUrl);
        registry.add("spring.datasource.username", () -> PostgresTestDatabase.APP_ROLE);
        registry.add("spring.datasource.password", () -> PostgresTestDatabase.APP_PASSWORD);
        registry.add("yhrm.people.datasource.username", () -> PostgresTestDatabase.HR_ROLE);
        registry.add("yhrm.people.datasource.password", () -> PostgresTestDatabase.HR_PASSWORD);
        registry.add("yhrm.attendance.datasource.username", () -> PostgresTestDatabase.ATT_ROLE);
        registry.add("yhrm.attendance.datasource.password", () -> PostgresTestDatabase.ATT_PASSWORD);
        registry.add("yhrm.payroll.datasource.username", () -> PostgresTestDatabase.PAY_ROLE);
        registry.add("yhrm.payroll.datasource.password", () -> PostgresTestDatabase.PAY_PASSWORD);
        registry.add("yhrm.recruitment.datasource.username", () -> PostgresTestDatabase.REC_ROLE);
        registry.add("yhrm.recruitment.datasource.password", () -> PostgresTestDatabase.REC_PASSWORD);
        registry.add("yhrm.saas.datasource.username", () -> PostgresTestDatabase.SAAS_ROLE);
        registry.add("yhrm.saas.datasource.password", () -> PostgresTestDatabase.SAAS_PASSWORD);
        registry.add("yhrm.saas.platform-datasource.username", () -> PostgresTestDatabase.PLATFORM_ROLE);
        registry.add("yhrm.saas.platform-datasource.password", () -> PostgresTestDatabase.PLATFORM_PASSWORD);
        registry.add("yhrm.saas.relay-datasource.username", () -> PostgresTestDatabase.RELAY_ROLE);
        registry.add("yhrm.saas.relay-datasource.password", () -> PostgresTestDatabase.RELAY_PASSWORD);
    }

    /** Issuer of the operator realm in tests (operator back-office, {@code /api/v1/platform/**}). */
    public static final String OPERATOR_ISSUER = "https://operators.test.local/realms/yhrm-operators";

    /** A bearer token of platform operator {@code operatorId} with the operator-realm {@code roles}. */
    protected static RequestPostProcessor asOperator(UUID operatorId, String... roles) {
        return jwt().jwt(j -> j.subject(operatorId.toString()).issuer(OPERATOR_ISSUER)
                .claim("realm_access", Map.of("roles", List.of(roles))));
    }

    /** A bearer token of {@code user} (subject = identity, tenant_id claim = user's tenant). */
    protected static RequestPostProcessor as(TestUser user) {
        return jwt().jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString()));
    }

}
