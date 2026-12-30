pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}

rootProject.name = "ikken"

include(
    "shared",
    "core",
    "store-sql",
    "datasource-clickhouse",
    "datasource-postgres",
    "datasource-render",
    "datasource-bigquery",
    "llm",
    "mail-smtp",
    "mcp",
    "server",
    "web",
    "e2e",
)
