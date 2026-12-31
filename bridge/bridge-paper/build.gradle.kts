plugins { id("aether.minecraft-plugin") }

description = "AETHER-Bridge: connects a Paper server to its AETHER node"

val platformApi: (String) -> Provider<String> by extensions
val checkCompatibility: (String) -> Unit by extensions

dependencies {
    api(project(":bridge:bridge-api"))
    implementation(project(":link:link-client"))
    compileOnly(platformApi("paper-api"))
    testImplementation(platformApi("paper-api"))
    testImplementation(libs.mockito)
}

tasks.shadowJar { archiveBaseName.set("aether-bridge") }

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("plugin.yml") { expand("version" to version) }
}

checkCompatibility("paper-api")
