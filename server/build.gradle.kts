import java.security.MessageDigest

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktor)
}

kotlin { jvmToolchain(25) }

application {
    mainClass.set("ikken.server.MainKt")
}

// Production web bundle, embedded as static resources (contract 00 §6).
val webDist: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation(project(":core"))
    implementation(project(":store-sql"))
    implementation(project(":datasource-clickhouse"))
    implementation(project(":datasource-postgres"))
    implementation(project(":datasource-render"))
    implementation(project(":datasource-bigquery"))
    implementation(project(":mcp"))
    implementation(project(":llm"))
    implementation(project(":mail-smtp"))
    implementation(libs.kotenv)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.json)
    implementation(libs.ktor.server.status.pages)
    implementation(libs.ktor.server.caching.headers)
    implementation(libs.ktor.server.conditional.headers)
    implementation(libs.ktor.server.body.limit)
    implementation(libs.ktor.server.websockets)
    implementation(libs.bouncycastle)
    implementation(libs.nimbus.jose.jwt)
    runtimeOnly(libs.logback)
    testImplementation(kotlin("test"))
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.mcp.sdk.client)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.clickhouse)
    webDist(project(path = ":web", configuration = "webDist"))
}

/**
 * The production bundle under a name that carries what is in it, and the page pointed at that name (contract 00 §6).
 * The page is never reused without asking, so a release is picked up at once; the bundle's name changes with its
 * content, so it can be kept for a year and no cache in front of the server — a CDN, a company proxy, a browser —
 * has to be told anything or asked again. A source map here fails the build: none may reach production.
 */
val fingerprintWeb by tasks.registering(Sync::class) {
    val target = layout.buildDirectory.dir("generated/web")
    from(webDist)
    into(target)
    eachFile { if (name == "ikken-web.js") name = fingerprinted(file) }
    doLast {
        val directory = target.get().asFile
        val maps = directory.walkTopDown().filter { it.extension == "map" }.toList()
        check(maps.isEmpty()) { "Source maps in the production web bundle: $maps" }
        val bundle = directory.listFiles().orEmpty().single { it.name.startsWith("ikken-web.") && it.name.endsWith(".js") }
        val page = File(directory, "index.html")
        page.writeText(page.readText().replace("/ikken-web.js", "/" + bundle.name))
    }
}

/** `ikken-web.<the first 8 bytes of the SHA-256 of the bundle>.js`. */
fun fingerprinted(bundle: File): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bundle.readBytes())
    return "ikken-web." + digest.take(8).joinToString("") { byte -> byte.toUByte().toString(16).padStart(2, '0') } + ".js"
}

tasks.processResources {
    from(fingerprintWeb) { into("static") }
    // `expand` does not register its values as inputs: without this a version change leaves the old text in place.
    inputs.property("version", project.version)
    filesMatching("ikken-version.txt") { expand("version" to project.version) }
}

// Libraries find their plugins and drivers through `META-INF/services` files, and several jars ship one under the same
// name: merged, not first-one-wins. Unmerged, the PostgreSQL Flyway module's list hid flyway-core's own and Flyway
// failed on SQLite at start, and pgjdbc was missing from the JDBC drivers (ADR 0026).
// Shadow drops a duplicate before merging unless it is let through: through for the service files only.
tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    filesNotMatching("META-INF/services/**") { duplicatesStrategy = DuplicatesStrategy.EXCLUDE }
    mergeServiceFiles()
}

tasks.test { useJUnitPlatform() }
