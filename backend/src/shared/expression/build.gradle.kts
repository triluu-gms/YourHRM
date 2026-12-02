// YourHRM Formula Language (YFL, ADR-0008): grammar, typed AST, type checker, function registry SPI, compiler to
// closure trees, sandboxed evaluator. Knows nothing about payroll: hosts (payroll, workflow conditions, eligibility
// rules) register their own function sets. No Spring, no I/O.
plugins {
    antlr
}

// The antlr plugin puts the ANTLR *tool* on the api classpath; only the runtime belongs there.
configurations.api {
    setExtendsFrom(extendsFrom.filterNot { it.name == "antlr" })
}

dependencies {
    antlr("org.antlr:antlr4:4.13.2")
    api("org.springframework.modulith:spring-modulith-api")   // @ApplicationModule only
    implementation("org.antlr:antlr4-runtime:4.13.2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.generateGrammarSource {
    arguments = arguments + listOf("-visitor", "-no-listener", "-Werror",
            "-package", "vn.yourhrm.shared.expression.internal.grammar")
}
