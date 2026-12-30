package vn.yourhrm;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.EvaluationResult;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.Entitled;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * ArchUnit guardrails (US-CORE-039, ADR-0001/0003/0006). The endpoint rule is also checked against a
 * deliberately broken fixture ({@code archfixture.UnguardedController}) to prove that it bites.
 */
class ArchitectureTest {

    static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("vn.yourhrm");

    /** Every @RestController handler declares @RequiresPermission or @PublicEndpoint. */
    static final ArchRule EVERY_ENDPOINT_DECLARES_A_PERMISSION = methods()
            .that().areDeclaredInClassesThat().areAnnotatedWith(RestController.class)
            .and().areMetaAnnotatedWith(RequestMapping.class)
            .should(declareAuthorisation())
            .because("US-CORE-039: no endpoint may bypass the authorisation service");

    @Test
    void everyEndpointDeclaresAPermissionOrIsMarkedPublic() {
        EVERY_ENDPOINT_DECLARES_A_PERMISSION.check(PRODUCTION);
    }

    @Test
    void theEndpointRuleDetectsAnUnguardedHandler() {
        JavaClasses fixture = new ClassFileImporter().importPackages("archfixture");
        EvaluationResult result = EVERY_ENDPOINT_DECLARES_A_PERMISSION.evaluate(fixture);
        assertThat(result.hasViolation()).isTrue();
        assertThat(result.getFailureReport().getDetails()).singleElement()
                .satisfies(d -> assertThat(d).contains("UnguardedController.open()"));
    }

    /**
     * BR-SAAS-008: every controller of a module sold separately (People, T&A, Payroll; Recruitment once it exists)
     * says whether the subscription gates it ({@code @Entitled}) or it is always on ({@code @Baseline}, R2-18), so a
     * new controller is never left ungated by accident.
     */
    static final ArchRule SELLABLE_MODULE_CONTROLLERS_DECLARE_ENTITLEMENT = classes()
            .that().areAnnotatedWith(RestController.class)
            .and().resideInAnyPackage("vn.yourhrm.people..", "vn.yourhrm.attendance..", "vn.yourhrm.payroll..",
                    "vn.yourhrm.recruitment..")
            .should().beAnnotatedWith(Entitled.class).orShould().beAnnotatedWith(Baseline.class)
            .because("BR-SAAS-008: a sellable module's endpoints are gated by the subscription or marked always-on");

    @Test
    void sellableModuleControllersDeclareTheirEntitlement() {
        SELLABLE_MODULE_CONTROLLERS_DECLARE_ENTITLEMENT.check(PRODUCTION);
    }

    @Test
    void tenantIsNeverReadFromRequestHeaders() {
        // Request headers may be read only by the TenantContextFilter (for the X-Request-Id correlation id) and the
        // ClientInfoResolver (User-Agent for the approval trail, BR-CORE-061) and the PlatformOperatorFilter (User-Agent
        // of an operator request for the audit); none reads tenant, user or operator from them. IdempotencyKeyResolver
        // reads the standard Idempotency-Key of a public API write (ADR-0014 §3); the key is stored per tenant (from
        // the credential) and client, so it never decides the tenant (PM decision D-dev4-14, 2026-12-16).
        // AgentApiController (P2C Dev3, BR-ATT-021) reads the X-Device-Credential of an on-premise connector agent:
        // the tenant comes from the verified credential (AgentApiService, SHA-256 match), never from a tenant header.
        // PayslipViewStepUp (SAAS-P2C-12, R2-Dev3) reads X-Yhrm-Client only to ask the installed PWA for a fresh
        // step-up before payslips; it can only tighten access and never decides the tenant or the user.
        noClasses().that().resideInAPackage("vn.yourhrm..")
                .and().doNotHaveSimpleName("TenantContextFilter")
                .and().doNotHaveSimpleName("PlatformOperatorFilter")
                .and().doNotHaveSimpleName("ClientInfoResolver")
                .and().doNotHaveSimpleName("IdempotencyKeyResolver")
                .and().doNotHaveSimpleName("AgentApiController")
                .and().doNotHaveSimpleName("PayslipViewStepUp")
                .should().callMethod(jakarta.servlet.http.HttpServletRequest.class, "getHeader", String.class)
                .orShould().dependOnClassesThat().haveFullyQualifiedName("org.springframework.web.bind.annotation.RequestHeader")
                .because("ADR-0003: tenant and user come only from the validated JWT, never from headers")
                .check(PRODUCTION);
    }

    @Test
    void modulesDoNotUseOtherModulesInternals() {
        noClasses().that().resideInAPackage("vn.yourhrm.shared..")
                .should().dependOnClassesThat().resideInAPackage("vn.yourhrm.core..")
                .because("ADR-0001: dependencies point from modules to the shared kernel, never back")
                .check(PRODUCTION);
    }

    @Test
    void domainHasNoWebOrJdbcDependencies() {
        noClasses().that().resideInAPackage("vn.yourhrm.core.internal.domain..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web..",
                        "org.springframework.jdbc..", "jakarta.servlet..")
                .check(PRODUCTION);
    }

    @Test
    void jdbcAccessStaysInInfrastructure() {
        noClasses().that().resideInAPackage("vn.yourhrm.core.internal.web..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.jdbc..", "java.sql..")
                .because("ADR-0003: data access runs in transactional application services / repositories")
                .check(PRODUCTION);
    }

    /** NFR-PAY-002 / US-PAY-002: payroll arithmetic is BigDecimal only, never float / double. */
    static ArchRule noFloatingPointIn(String packageIdentifier) {
        return classes()
                .that().resideInAPackage(packageIdentifier)
                .should(notUseFloatingPoint())
                .because("NFR-PAY-002: payroll money and quantities are BigDecimal with explicit rounding");
    }

    @Test
    void payrollUsesNoFloatingPoint() {
        noFloatingPointIn("vn.yourhrm.payroll..").check(PRODUCTION);
    }

    /** US-PAY-002: the formula language computes payroll amounts, so the same rule holds there. */
    @Test
    void theFormulaLanguageUsesNoFloatingPoint() {
        noFloatingPointIn("vn.yourhrm.shared.expression..").check(PRODUCTION);
    }

    /**
     * US-PAY-006 sandbox: the evaluator has no reflection, I/O, network, process, thread or clock access. The only
     * exception is {@code Messages}, which reads its own vi/en bundles from the classpath once.
     */
    @Test
    void theFormulaLanguageIsSandboxed() {
        noClasses().that().resideInAPackage("vn.yourhrm.shared.expression..")
                .and().doNotHaveFullyQualifiedName("vn.yourhrm.shared.expression.Messages")
                .should().dependOnClassesThat().resideInAnyPackage("java.lang.reflect..", "java.io..", "java.nio..",
                        "java.net..", "java.sql..", "java.lang.invoke..")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Runtime")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.ProcessBuilder")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.System")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.lang.Thread")
                .orShould().dependOnClassesThat().haveFullyQualifiedName("java.time.Clock")
                .because("ADR-0008 / US-PAY-006: a tenant's formula can never reach the JVM or another tenant")
                .check(PRODUCTION);
    }

    @Test
    void theFormulaLanguageKnowsNoModule() {
        noClasses().that().resideInAPackage("vn.yourhrm.shared.expression..")
                .should().dependOnClassesThat().resideInAnyPackage("vn.yourhrm.payroll..", "vn.yourhrm.core..",
                        "vn.yourhrm.people..", "vn.yourhrm.attendance..", "org.springframework.jdbc..",
                        "org.springframework.web..")
                .check(PRODUCTION);
    }

    @Test
    void theFloatingPointRuleDetectsADouble() {
        JavaClasses fixture = new ClassFileImporter().importPackages("archfixture");
        EvaluationResult result = noFloatingPointIn("archfixture..").evaluate(fixture);
        assertThat(result.hasViolation()).isTrue();
        assertThat(String.join("\n", result.getFailureReport().getDetails()))
                .contains("FloatingPointMoney.approximate").doesNotContain("FloatingPointMoney.exact");
    }

    @Test
    void payrollDomainHasNoWebOrJdbcDependencies() {
        noClasses().that().resideInAPackage("vn.yourhrm.payroll.internal.domain..")
                .should().dependOnClassesThat().resideInAnyPackage("org.springframework.web..",
                        "org.springframework.jdbc..", "jakarta.servlet..", "java.sql..")
                .check(PRODUCTION);
    }

    /** architecture-overview §3: every module depends on SaaS, so SaaS depends on no module (shared/* only). */
    @Test
    void saasDependsOnNoOtherModule() {
        noClasses().that().resideInAPackage("vn.yourhrm.saas..")
                .should().dependOnClassesThat().resideInAnyPackage("vn.yourhrm.core..", "vn.yourhrm.people..",
                        "vn.yourhrm.attendance..", "vn.yourhrm.payroll..", "vn.yourhrm.recruitment..")
                .because("SaaS reaches the modules only through shared SPIs and events (architecture-overview §3)")
                .check(PRODUCTION);
    }

    /** Statutory rates and amounts are exact: the Legal Parameter Service never hands out a double. */
    @Test
    void legalParametersUseNoFloatingPoint() {
        noFloatingPointIn("vn.yourhrm.saas..").check(PRODUCTION);
    }

    private static final Set<String> FLOATING = Set.of("float", "double", "java.lang.Float",
            "java.lang.Double");

    private static ArchCondition<JavaClass> notUseFloatingPoint() {
        return new ArchCondition<>("not use float / double") {
            @Override
            public void check(JavaClass c, ConditionEvents events) {
                c.getFields().stream().filter(f -> FLOATING.contains(f.getRawType().getName()))
                        .forEach(f -> events.add(SimpleConditionEvent.violated(f, f.getFullName() + " is "
                                + f.getRawType().getName())));
                c.getCodeUnits().forEach(u -> {
                    boolean bad = FLOATING.contains(u.getRawReturnType().getName())
                            || u.getRawParameterTypes().stream().anyMatch(t -> FLOATING.contains(t.getName()));
                    if (bad) {
                        events.add(SimpleConditionEvent.violated(u, u.getFullName() + " takes or returns float / "
                                + "double"));
                    }
                });
                c.getMethodCallsFromSelf().stream().filter(call -> {
                    var target = call.getTarget();
                    return FLOATING.contains(target.getOwner().getName())
                            || FLOATING.contains(target.getRawReturnType().getName())
                            || target.getRawParameterTypes().stream().anyMatch(t -> FLOATING.contains(t.getName()));
                }).forEach(call -> events.add(SimpleConditionEvent.violated(call, call.getOrigin().getFullName()
                        + " calls " + call.getTarget().getFullName() + " (float / double)")));
            }
        };
    }

    /**
     * A controller of the operator back-office: its class-level mapping is {@code /api/v1/platform} or under
     * {@code /api/v1/platform/} (both are served by the operator security chain only).
     */
    private static boolean isPlatformController(JavaClass owner) {
        return owner.tryGetAnnotationOfType(RequestMapping.class)
                .map(m -> java.util.Arrays.stream(m.value())
                        .anyMatch(p -> p.equals("/api/v1/platform") || p.startsWith("/api/v1/platform/")))
                .orElse(false);
    }

    private static ArchCondition<JavaMethod> declareAuthorisation() {
        return new ArchCondition<>("be annotated with @RequiresPermission or @PublicEndpoint "
                + "(@RequiresPlatformRole on the operator back-office)") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                boolean ok = isPlatformController(method.getOwner())
                        ? method.isAnnotatedWith(RequiresPlatformRole.class)
                        : method.isAnnotatedWith(RequiresPermission.class)
                                || method.isAnnotatedWith(PublicEndpoint.class)
                                || method.getOwner().isAnnotatedWith(RequiresPermission.class);
                if (!ok) {
                    events.add(SimpleConditionEvent.violated(method,
                            method.getFullName() + " declares neither @RequiresPermission nor @PublicEndpoint"));
                }
            }
        };
    }

}
