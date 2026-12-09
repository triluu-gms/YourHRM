// SaaS Platform module (vn.yourhrm.saas, schema saas): tenant lifecycle, entitlements, billable count, operator
// back-office, privacy registries and the Legal Parameter Service. Own pool + login role yhrm_app_saas (ADR-0021).
// Dependency rule (architecture-overview §3): SaaS depends on shared/* only, never on Core or another module.
dependencies {
    implementation(project(":shared:common"))
    implementation(project(":shared:auth"))
    implementation(project(":shared:workflow"))     // process type saas.LEGAL_PARAM_OVERRIDE (Core implements it)
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("com.github.ben-manes.caffeine:caffeine")
    // Excel (access log export, master-data upload, PD inventory, report exports: streaming SXSSF) and PDF with an
    // embedded Vietnamese font. Same versions Core and Payroll already bring to the runtime (no new artifact).
    implementation("org.apache.poi:poi-ooxml:5.4.1")
    implementation("io.github.openhtmltopdf:openhtmltopdf-pdfbox:1.1.28")
    implementation("org.springframework.boot:spring-boot-starter-mail")   // system e-mail SMTP relay (US-SAAS-058)

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
