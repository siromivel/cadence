plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.spotless)
    application
}

kotlin { jvmToolchain(21) }

application {
    mainClass = "cadence.CadenceApplicationKt"
    applicationDefaultJvmArgs = listOf("-Xmx256m", "-XX:+UseSerialGC")
}

dependencies {
    implementation(platform(libs.dropwizard.dependencies))
    implementation(platform(libs.dropwizard.bom))
    implementation(libs.dropwizard.assets)
    implementation(libs.dropwizard.core)
    implementation(libs.dropwizard.jdbi3)
    implementation(libs.flyway.core)
    implementation(libs.jackson.module.kotlin)
    implementation(libs.jdbi.kotlin)
    implementation(libs.jdbi.postgres)
    implementation(libs.kotlinx.html)
    runtimeOnly(libs.flyway.postgresql)
    runtimeOnly(libs.postgresql)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.dropwizard.testing)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Fail on a @Test method JUnit would otherwise skip, such as one that returns a value.
    systemProperty("junit.platform.discovery.issue.severity.critical", "WARNING")
}

// `./gradlew run` serves on :8090 against `mise run db`.
tasks.named<JavaExec>("run") { args("server", "config.yml") }

spotless {
    kotlin { ktfmt(libs.versions.ktfmt.get()).kotlinlangStyle() }
    kotlinGradle { ktfmt(libs.versions.ktfmt.get()).kotlinlangStyle() }
}
