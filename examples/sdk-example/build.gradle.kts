plugins {
    id("aether.java-library")
    application
}

description = "Examples for the AETHER Java SDK"

dependencies {
    implementation(project(":sdk"))
    runtimeOnly(libs.logback)
}

application { mainClass.set("com.example.sdk.NetworkWatch") }

tasks.register<JavaExec>("eventNight") {
    group = "application"
    description = "Runs the example that prepares servers for an event: --args='<group> <count>'"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.example.sdk.EventNight")
}
