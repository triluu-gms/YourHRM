// Payroll module (vn.yourhrm.payroll, schema pay): pay component catalogue and, in later stories, formulas (YFL),
// pay groups and calendars, payroll runs, SI / PIT, payslips, bank files and GL export.
// Own pool + login role yhrm_app_pay (ADR-0021).
dependencies {
    implementation(project(":shared:common"))
    implementation(project(":shared:auth"))
    implementation(project(":shared:expression"))   // YFL (ADR-0008, BR-PAY-005)
    implementation(project(":shared:workflow"))     // process types (pay.RUN_APPROVAL)
    implementation(project(":modules:time-attendance"))   // api only: AttendanceCategories, HolidayCalendars, PayrollInbound
    implementation(project(":modules:core"))              // api only: Notifications, Settings, JobCatalogue, LegalEntityBankAccounts, WorkflowDefinitions
    implementation(project(":modules:people"))            // api only: CompensationCatalogue SPI (IF-PAY-P-01/02), StatutoryIdentities
    implementation(project(":modules:saas-platform"))   // api only: report catalogue / output file / statutory template SPIs
    implementation("org.apache.poi:poi-ooxml:5.4.1")              // VSS declaration files (BR-PAY-047)
    // Payslip PDF: AES-256 password protection for e-mail (US-PAY-096) and print-batch merge (US-PAY-097). Same
    // version Core already brings to the runtime through openhtmltopdf-pdfbox 1.1.28 (no new artifact).
    implementation("org.apache.pdfbox:pdfbox:3.0.3")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
