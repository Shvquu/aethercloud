plugins {
    id("aether.java-library")
    application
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
