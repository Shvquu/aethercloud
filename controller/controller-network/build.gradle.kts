plugins { id("aether.java-library") }

dependencies {
    api(project(":controller:controller-core"))
    testImplementation(testFixtures(project(":controller:controller-database")))
}
