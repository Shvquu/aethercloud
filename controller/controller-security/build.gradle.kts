plugins { id("aether.java-library") }

dependencies {
    api(project(":controller:controller-database"))
    api(project(":protocol"))
    implementation(libs.bouncycastle.pkix)
    implementation(libs.spring.security.crypto)
    testImplementation(testFixtures(project(":controller:controller-database")))
}
