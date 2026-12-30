plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    // The series Render answers are loaded into an in-memory database that the author's statement then runs on (ADR 0033).
    implementation(libs.sqlite.jdbc)
    testImplementation(kotlin("test"))
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
