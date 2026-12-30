// Recruitment module (vn.yourhrm.recruitment, schema rec, BRD 05, Phase 2): staffing plans, requisitions, openings and
// postings, candidates and applications, pipeline, interviews, offers, pre-boarding, the rec.CandidateHired hand-off to
// People and referrals. Own pool + login role yhrm_app_rec (ADR-0021).
dependencies {
    implementation(project(":shared:common"))
    implementation(project(":shared:auth"))
    implementation(project(":shared:workflow"))   // REC_PLAN, REC_REQUISITION, REC_OFFER approvals (Core engine)
    implementation(project(":modules:saas-platform"))
    implementation(project(":modules:core"))
    // consumer of People's and Payroll's published APIs only (employee directory, person match, band, gross<->net)
    implementation(project(":modules:people"))
    implementation(project(":modules:payroll"))
    implementation(project(":modules:time-attendance"))   // published holiday calendar (C27/C28)
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.apache.poi:poi-ooxml:5.4.1")   // report exports, same version as the other modules

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
