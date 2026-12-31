plugins {
    id("aether.java-library")
    application
}

description = "Command line client of AETHER"

dependencies {
    implementation(project(":sdk"))
    implementation(libs.jackson.yaml)
    implementation(libs.picocli)
    // Only the distribution is silent; programs that embed the client choose their own logging.
    runtimeOnly("org.slf4j:slf4j-nop")
}

application {
    mainClass.set("cloud.aether.cli.Main")
    applicationName = "aether"
    // A client that runs for a moment: start fast and stay small.
    applicationDefaultJvmArgs = listOf("-XX:TieredStopAtLevel=1", "-XX:+UseSerialGC", "-Xshare:auto", "-Xmx256m")
}
