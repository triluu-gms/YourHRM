// Keycloak extensions of YourHRM (SP-8, ADR-0005): the e-mail one-time-code authenticator and the "yourhrm" login /
// e-mail theme. Built against the Keycloak version of infra/docker (26.3), Java 21 bytecode (Keycloak's runtime).
// Build: ../../backend/gradlew -p . jar   →   build/libs/yhrm-keycloak-extensions.jar
// The compose file mounts build/libs into /opt/keycloak/providers.
plugins {
    java
}

val keycloakVersion = "26.3.5"

repositories {
    mavenCentral()
}

dependencies {
    compileOnly("org.keycloak:keycloak-server-spi:$keycloakVersion")
    compileOnly("org.keycloak:keycloak-server-spi-private:$keycloakVersion")
    compileOnly("org.keycloak:keycloak-services:$keycloakVersion")
    compileOnly("org.keycloak:keycloak-core:$keycloakVersion")
    compileOnly("jakarta.ws.rs:jakarta.ws.rs-api:3.1.0")
    compileOnly("org.jboss.logging:jboss-logging:3.6.1.Final")
}

tasks.withType<JavaCompile> {
    options.release = 21
    options.encoding = "UTF-8"
}

tasks.jar {
    archiveFileName = "yhrm-keycloak-extensions.jar"
}
