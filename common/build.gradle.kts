plugins { id("aether.published") }

description = "What the AETHER libraries share: JSON, errors, versions"

dependencies {
    api(libs.jackson.databind)
    api(libs.slf4j.api)
    implementation(libs.jackson.yaml)
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("**/version.properties") { expand("version" to version) }
}
