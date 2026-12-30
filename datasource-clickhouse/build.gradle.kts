plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    implementation(libs.clickhouse.client)
    testImplementation(kotlin("test"))
    testImplementation(libs.testcontainers.clickhouse)
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
