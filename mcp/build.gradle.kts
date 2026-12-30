plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    // The chat agent (ADR 0021) lives here, next to the tools it gives to the model; its callers hand it an `LlmClient`.
    implementation(project(":llm"))
    implementation(libs.mcp.sdk.server)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.json)
    testImplementation(kotlin("test"))
    testImplementation(project(":store-sql"))
    // The fake datasource of the tests writes SQL with the real PostgreSQL rules.
    testImplementation(project(":datasource-postgres"))
    testImplementation(libs.mcp.sdk.client)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.json.schema.validator)
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
