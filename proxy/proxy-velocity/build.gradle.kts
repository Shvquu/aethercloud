plugins { id("aether.minecraft-plugin") }

description = "AETHER-Proxy: makes a Velocity proxy part of an AETHER network"

val platformApi: (String) -> Provider<String> by extensions
val checkCompatibility: (String) -> Unit by extensions

dependencies {
    api(project(":proxy:proxy-api"))
    implementation(project(":link:link-client"))
    compileOnly(platformApi("velocity-api"))
    testImplementation(platformApi("velocity-api"))
    testImplementation(libs.mockito)
}

tasks.shadowJar { archiveBaseName.set("aether-proxy") }

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("velocity-plugin.json") { expand("version" to version) }
}

checkCompatibility("velocity-api")
