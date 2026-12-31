plugins { id("aether.java-library") }

description = "Example of an AETHER controller module: sends alerts and events to a webhook"

base.archivesName.set("example-webhook")

// The controller provides the module API and everything it brings at runtime, so the jar contains only this module.
dependencies {
    compileOnly(project(":modules:module-api"))
    testImplementation(testFixtures(project(":modules:module-api")))
    testImplementation(project(":modules:module-api"))
    testRuntimeOnly(libs.logback)
}
