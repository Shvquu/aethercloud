plugins {
    id("aether.java-library")
    id("aether.release")
}

dependencies {
    api(project(":controller:controller-core"))
    api(project(":controller:controller-network"))
    api(project(":modules:module-api"))
    implementation(libs.spring.boot.webmvc)
    implementation(libs.spring.boot.websocket)
    testImplementation(testFixtures(project(":controller:controller-database")))
    testImplementation(libs.spring.boot.test)
}

application {
    mainClass.set("cloud.aether.controller.api.ControllerMain")
    applicationName = "aether-controller"
    applicationDefaultJvmArgs = listOf("-Xms256m", "-Xmx1g", "-XX:+ExitOnOutOfMemoryError")
}

// The release for machines: application, dashboard, bundled modules, command line and install scripts.
fun incoming(name: String) = configurations.create(name) {
    isCanBeConsumed = false
    isTransitive = false
}
val dashboardSite = incoming("dashboardSite")
val bundledModules = incoming("bundledModules")
val commandLine = incoming("commandLine")
dependencies {
    dashboardSite(project(mapOf("path" to ":dashboard", "configuration" to "site")))
    bundledModules(project(":modules:cloudflare"))
    commandLine(project(mapOf("path" to ":cli", "configuration" to "installation")))
}

distributions.main {
    distributionBaseName.set("aether-controller")
    contents {
        into("dashboard") { from(dashboardSite) }
        into("modules") { from(bundledModules) }
        // Archives do not keep the permissions of files, so that every machine builds the same ones.
        into("cli") {
            from(commandLine) { exclude("bin/aether") }
            from(commandLine) {
                include("bin/aether")
                filePermissions { unix("rwxr-xr-x") }
            }
        }
        into("systemd") { from(layout.settingsDirectory.dir("deployment/systemd")) { include("aether-controller.service", "aether-tunnel.service") } }
        into("config") { from(layout.settingsDirectory.file("deployment/examples/controller.yml")) }
        from(layout.settingsDirectory.file("deployment/install/common.sh"))
        from(layout.settingsDirectory.file("deployment/install/update.sh")) { filePermissions { unix("rwxr-xr-x") } }
        from(layout.settingsDirectory.dir("deployment/install/controller")) { filePermissions { unix("rwxr-xr-x") } }
    }
}

// ApiTest checks that the documentation covers the whole API.
tasks.test { inputs.file(rootProject.file("documentation/API.md")).withPathSensitivity(PathSensitivity.NONE) }
