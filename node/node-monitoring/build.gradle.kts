plugins { id("aether.java-library") }

dependencies {
    api(project(":api:api-models"))
    implementation(libs.oshi)
}
