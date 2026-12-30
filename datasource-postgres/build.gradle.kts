plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    implementation(libs.postgresql)
    implementation(libs.hikari)
    testImplementation(kotlin("test"))
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.logback)
}

tasks.test {
    useJUnitPlatform()
    // Not UTC, so the tests prove that results do not depend on the JVM zone pgjdbc sends at connection start.
    systemProperty("user.timezone", "Asia/Tokyo")
}
