plugins {
    id("aether.java-library")
    application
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
    applicationDefaultJvmArgs = listOf("-Xms64m", "-Xmx256m", "-XX:+ExitOnOutOfMemoryError")
}
