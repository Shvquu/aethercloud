plugins { id("aether.java-library") }

dependencies {
    api(project(":controller:controller-security"))
    api(project(":protocol"))
    implementation(libs.lettuce)
    testImplementation(testFixtures(project(":controller:controller-database")))
}
