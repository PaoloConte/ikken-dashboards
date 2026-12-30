plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    api(project(":shared"))
    api(libs.coroutines.core)
    api(libs.itsok)
    implementation(libs.snakeyaml.engine)
    testImplementation(kotlin("test"))
    // Only the tests: the log statements are asserted against the real `SqlWriter`s, so a fake emitter cannot drift
    // from what ships (contract 08). `core` itself never depends on a datasource module (contract 00 §2).
    testImplementation(project(":datasource-clickhouse"))
    testImplementation(project(":datasource-postgres"))
}

tasks.test { useJUnitPlatform() }
