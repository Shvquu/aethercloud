plugins { id("aether.java-library") }

dependencies {
    testImplementation(project(":controller:controller-network"))
    testImplementation(testFixtures(project(":controller:controller-database")))
    testImplementation(project(":node:node-agent"))
    testImplementation(project(":link:link-client"))
    testRuntimeOnly(libs.logback)
}
