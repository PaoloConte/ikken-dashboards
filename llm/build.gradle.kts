plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    api(libs.serialization.json)
    api(libs.coroutines.core)
    api(libs.itsok)
    api(libs.ktor.client.core)
    implementation(libs.ktor.client.cio)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.netty)
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
