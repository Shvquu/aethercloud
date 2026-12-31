plugins { id("aether.java-library") }

dependencies {
    api(project(":protocol"))
    api(project(":node:node-process"))
    implementation(libs.night.config.toml)
}
