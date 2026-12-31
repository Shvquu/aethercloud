pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "aether-cloud"

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // Optional offline mirror for locally built Minecraft platform APIs (see DEVELOPMENT.md).
        providers.gradleProperty("aether.platformRepo").orNull?.let { path ->
            maven(uri(path)) { name = "aetherPlatform" }
        }
        exclusiveContent {
            forRepository { maven(rootDir.resolve("gradle/repository")) { name = "replacements" } }
            filter { includeVersion("net.kyori", "adventure-bom", "4.25.0-SNAPSHOT") }
        }
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/") {
            name = "papermc"
            content {
                includeGroup("io.papermc.paper")
                includeGroup("com.velocitypowered")
                includeGroup("com.mojang")
                includeGroup("net.md-5")
            }
        }
    }
}

include(
    "common",
    "protocol",
    "api:api-models",
    "sdk",
    "cli",
    "controller:controller-core",
    "controller:controller-database",
    "controller:controller-security",
    "controller:controller-network",
    "controller:controller-api",
    "node:node-process",
    "node:node-deployment",
    "node:node-monitoring",
    "node:node-agent",
    "link:link-client",
    "bridge:bridge-api",
    "bridge:bridge-paper",
    "proxy:proxy-api",
    "proxy:proxy-velocity",
    "modules:module-api",
    "modules:cloudflare",
    "dashboard",
    "tests:e2e",
    "examples:sdk-example",
    "examples:module-example",
)
