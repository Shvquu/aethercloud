plugins { id("aether.java-library") }

dependencies {
    testImplementation(project(":controller:controller-api"))
    testImplementation(project(":controller:controller-network"))
    testImplementation(project(":sdk"))
    testImplementation(project(":cli"))
    testImplementation(testFixtures(project(":controller:controller-database")))
    testImplementation(project(":node:node-agent"))
    testImplementation(project(":link:link-client"))
    testImplementation(libs.picocli)
    testImplementation("org.springframework:spring-context")
    testRuntimeOnly(libs.logback)
}
configurations.testRuntimeClasspath { exclude(group = "org.slf4j", module = "slf4j-nop") }
