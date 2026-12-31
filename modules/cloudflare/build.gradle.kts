plugins {
    id("aether.java-library")
    `java-test-fixtures`
}

description = "AETHER Cloudflare module: keeps DNS records and Spectrum applications in step with the network"

// The jar is a module for the controller, which provides all of these at runtime.
dependencies {
    compileOnly(project(":modules:module-api"))
    testImplementation(project(":modules:module-api"))
    testImplementation(testFixtures(project(":modules:module-api")))
    testFixturesImplementation(project(":common"))
    testFixturesImplementation(libs.jackson.databind)
    testRuntimeOnly(libs.logback)
}

dependencies { "testFixturesImplementation"(platform(libs.spring.boot.bom)) }

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("META-INF/aether-module.json") { expand("version" to version) }
}
