// Spring Boot application: bootstrap and wiring only (ADR-0001). Integration, modularity and architecture tests live here.
plugins {
    id("org.springframework.boot")
}

springBoot {
    // vn.yourhrm.migration.SchemaMigrationMain is a second main class (the migration job), not the application.
    mainClass = "vn.yourhrm.YourHrmApplication"
}

// Schema migrations (ADR-0031, database/postgresql/migrations/README.md). Each frozen DDL baseline file becomes
// db/migration/<location>/V1__baseline.sql (psql meta-commands commented out, line numbers kept), next to the
// location's migrations from database/postgresql/migrations/<location>/.
val dbDir = rootProject.projectDir.resolve("../database/postgresql")
val dbBaselines = mapOf(
    "bootstrap" to "000_extensions_roles.sql",
    "saas" to "001_saas.sql",
    "core" to "002_core.sql",
    "hr" to "003_hr.sql",
    "att" to "004_att.sql",
    "pay" to "005_pay.sql",
    "rec" to "006_rec.sql",
    "publications" to "007_publications.sql",
)
val generateDbMigrations = tasks.register<Sync>("generateDbMigrations") {
    description = "Packages the frozen DDL baseline and the migrations as Flyway locations."
    into(layout.buildDirectory.dir("generated/db-migration"))
    filteringCharset = "UTF-8"
    dbBaselines.forEach { (location, file) ->
        from(dbDir.resolve("ddl/$file")) {
            rename { "V1__baseline.sql" }
            into("db/migration/$location")
            filter { line: String -> if (line.startsWith("\\")) "-- (psql only) $line" else line }
        }
    }
    from(dbDir.resolve("migrations")) {
        include("*/V*.sql", "*/R__*.sql", "*/*.sql.conf")
        into("db/migration")
    }
}
sourceSets["main"].resources.srcDir(generateDbMigrations)

// Applies pending migrations to the local stack (infra/docker): ./gradlew :app:dbMigrate [-PbaselineExisting]
tasks.register<JavaExec>("dbMigrate") {
    description = "Applies the schema migrations (Flyway, ADR-0031) to YHRM_DB_URL (default: local docker stack)."
    group = "database"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "vn.yourhrm.migration.SchemaMigrationMain"
    fun env(name: String, dflt: String) = providers.environmentVariable(name).getOrElse(dflt)
    systemProperty("yhrm.db.url", env("YHRM_DB_URL", "jdbc:postgresql://localhost:5432/yhrm"))
    systemProperty("yhrm.db.admin.user", env("YHRM_DB_ADMIN_USER", "postgres"))
    systemProperty("yhrm.db.admin.password", env("YHRM_DB_ADMIN_PASSWORD", "postgres_dev"))
    systemProperty("yhrm.db.migrator.user", env("YHRM_DB_MIGRATOR_USER", "yhrm_migrator"))
    systemProperty("yhrm.db.migrator.password", env("YHRM_DB_MIGRATOR_PASSWORD", "yhrm_dev"))
    systemProperty("yhrm.migration.baselineExisting", providers.gradleProperty("baselineExisting").isPresent.toString())
}

// Checks that YHRM_DB_URL has every migration of this build, as the application role (US-TECH-027/028; the same
// comparison the application makes at start-up, vn.yourhrm.migration.SchemaVersionGuard). Exit 1 = behind.
tasks.register<JavaExec>("dbCheck") {
    description = "Fails when the database (YHRM_DB_URL, default: local docker stack) lacks migrations of this build."
    group = "database"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass = "vn.yourhrm.migration.SchemaVersionCheckMain"
    fun env(name: String, dflt: String) = providers.environmentVariable(name).getOrElse(dflt)
    systemProperty("yhrm.db.url", env("YHRM_DB_URL", "jdbc:postgresql://localhost:5432/yhrm"))
    systemProperty("yhrm.db.app.user", env("YHRM_DB_USER", "yhrm_app_core"))
    systemProperty("yhrm.db.app.password", env("YHRM_DB_PASSWORD", "yhrm_dev"))
}

dependencies {
    implementation(project(":shared:common"))
    implementation(project(":shared:auth"))
    implementation(project(":shared:workflow"))
    implementation(project(":modules:saas-platform"))
    implementation(project(":modules:core"))
    implementation(project(":modules:people"))
    implementation(project(":modules:time-attendance"))
    implementation(project(":modules:payroll"))
    implementation(project(":modules:recruitment"))

    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-cache")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    implementation("org.flywaydb:flyway-core")                 // schema migrations (ADR-0031), vn.yourhrm.migration
    implementation("org.flywaydb:flyway-database-postgresql")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.4.2")
    testImplementation("org.apache.poi:poi-ooxml:5.4.1")
    testImplementation("org.apache.pdfbox:pdfbox:3.0.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test>().configureEach {
    // A throw-away Testcontainers PostgreSQL 17 is built by the Flyway runner (frozen DDL baseline + migrations).
    systemProperty("yhrm.ddl.dir", rootProject.projectDir.resolve("../database/postgresql/ddl").canonicalPath)
    systemProperty("yhrm.seed.file", projectDir.resolve("src/main/resources/dev/seed-dev-tenant.sql").canonicalPath)
    inputs.dir(rootProject.projectDir.resolve("../database/postgresql/ddl")).withPropertyName("ddl").withPathSensitivity(PathSensitivity.RELATIVE)
    // Release data files (master data, legal packs; X5 / Q7), checked by ReleaseData* tests.
    val releaseData = rootProject.projectDir.resolve("../database/postgresql/release-data")
    systemProperty("yhrm.release-data.dir", releaseData.canonicalPath)
    inputs.dir(releaseData).withPropertyName("releaseData").withPathSensitivity(PathSensitivity.RELATIVE)
    System.getProperty("yhrm.release-data.regenerate")?.let { systemProperty("yhrm.release-data.regenerate", it) }
}

// Tests that start their own Spring context with a real server port (JUnit tag 'real-server', e.g. UploadLimitIT):
// a second full context next to the ones the Spring test cache already holds does not fit the 768m test heap, so
// they run in their own JVM right after the default test task (./gradlew :app:realServerTest runs them alone).
val realServerTest = tasks.register<Test>("realServerTest") {
    description = "Runs the tests that need a real servlet container (JUnit tag 'real-server') in their own JVM."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("real-server") }
}

tasks.named<Test>("test") {
    // Performance tests (tests/performance/README.md) never run in the default build.
    useJUnitPlatform { excludeTags("perf", "real-server") }
    finalizedBy(realServerTest)
}

// T&A performance tests (NFR-ATT-002 / 003): ./gradlew :app:perfTest -Dperf.employees=10000 (needs Docker).
// Every -Dperf.* property of the Gradle invocation is passed to the test JVM.
tasks.register<Test>("perfTest") {
    description = "Runs the performance tests (JUnit tag 'perf') against Testcontainers PostgreSQL 17."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform { includeTags("perf") }
    shouldRunAfter(tasks.named("test"))
    maxHeapSize = providers.systemProperty("perf.heap").getOrElse("3g")
    outputs.upToDateWhen { false }
    System.getProperties().stringPropertyNames().filter { it.startsWith("perf.") && it != "perf.heap" }
        .forEach { systemProperty(it, System.getProperty(it)) }
    systemProperty("perf.reportFile", System.getProperty("perf.reportFile")
        ?: layout.buildDirectory.file("perf/att-perf.csv").get().asFile.absolutePath)
    testLogging {
        showStandardStreams = true
        events("passed", "failed", "skipped")
    }
}
