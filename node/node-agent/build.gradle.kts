plugins {
    id("aether.java-library")
    id("aether.release")
}

dependencies {
    api(project(":node:node-deployment"))
    api(project(":node:node-monitoring"))
    api(project(":node:node-process"))
    api(project(":protocol"))
    implementation(libs.picocli)
    runtimeOnly(libs.logback)
}

application {
    mainClass.set("cloud.aether.node.agent.NodeMain")
    applicationName = "aether-node"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED", "-Xms64m", "-Xmx256m", "-XX:+ExitOnOutOfMemoryError")
}

// The release for machines: agent, the plugins for its servers and proxies, and install scripts.
val plugins = configurations.create("bundledPlugins") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    plugins(project(mapOf("path" to ":bridge:bridge-paper", "configuration" to "shadow")))
    plugins(project(mapOf("path" to ":proxy:proxy-velocity", "configuration" to "shadow")))
}

distributions.main {
    distributionBaseName.set("aether-node")
    contents {
        into("plugins") { from(plugins) }
        into("systemd") { from(layout.settingsDirectory.file("deployment/systemd/aether-node.service")) }
        into("config") { from(layout.settingsDirectory.file("deployment/examples/node.yml")) }
        from(layout.settingsDirectory.file("deployment/install/common.sh"))
        from(layout.settingsDirectory.file("deployment/install/update.sh")) { filePermissions { unix("rwxr-xr-x") } }
        from(layout.settingsDirectory.dir("deployment/install/node")) { filePermissions { unix("rwxr-xr-x") } }
    }
}
