plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin { jvmToolchain(25) }

dependencies {
    implementation(project(":core"))
    implementation(libs.jakarta.mail.api)
    runtimeOnly(libs.angus.mail)
    testImplementation(kotlin("test"))
    // GreenMail brings Angus as one jar with the API inside: the same classes as the two above, left out.
    testImplementation(libs.greenmail) { exclude(group = "org.eclipse.angus", module = "jakarta.mail") }
    testRuntimeOnly(libs.logback)
}

tasks.test { useJUnitPlatform() }
