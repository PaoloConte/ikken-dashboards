plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.flyway.core)
    implementation(libs.flyway.database.postgresql)
    implementation(libs.sqlite.jdbc)
    implementation(libs.postgresql)
    implementation(libs.hikari)
    testImplementation(kotlin("test"))
    testImplementation(libs.exposed.migration.core)
    testImplementation(libs.exposed.migration.jdbc)
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
