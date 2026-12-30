plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(libs.playwright)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.clickhouse)
    testImplementation(libs.mcp.sdk.client)
    testImplementation(libs.ktor.client.cio)
    // A mail server inside the test JVM, for what the fat jar sends (ADR 0023).
    testImplementation(libs.greenmail)
    // Signs the ID tokens of the identity provider the tests stand up (ADR 0035).
    testImplementation(libs.nimbus.jose.jwt)
    testRuntimeOnly(libs.logback)
}

// Browser tests against the real fat jar. They drive the locally installed Chrome (no browser download).
tasks.test {
    useJUnitPlatform()
    val fatJar = project(":server").tasks.named("buildFatJar")
    val fatJarFile = project(":server").layout.buildDirectory.file("libs/server-all.jar")
    dependsOn(fatJar)
    // The jar is what is tested: without it as an input the task stays up to date when only `web` or `server` change.
    inputs.file(fatJarFile)
    systemProperty("ikken.fatJar", fatJarFile.get().asFile.path)
    environment("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")
    // Every case already boots its own server on a free port with its own data directory, so the cases share nothing
    // and the classes can run two at a time: the 120 cases at ~5 s each are minutes of wall clock otherwise. Two and
    // not more — a fork is a test JVM, a fat jar, a Chrome and, on first use, its own database containers, and at
    // four of those the machine is oversubscribed and the timing the cases assume stops holding (2026-09-21).
    maxParallelForks = 2
}
