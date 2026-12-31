plugins { application }

val aether = providers.gradleProperty("aether").get()

// The API for plugins promises to bring nothing with it.
val alone = configurations.create("alone")

dependencies {
    implementation("cloud.aether:aether-sdk:$aether")
    implementation("cloud.aether:aether-module-api:$aether")
    implementation(testFixtures("cloud.aether:aether-module-api:$aether"))
    implementation("cloud.aether:aether-bridge-api:$aether")
    implementation("cloud.aether:aether-proxy-api:$aether")
    alone("cloud.aether:aether-bridge-api:$aether")
    alone("cloud.aether:aether-proxy-api:$aether")
}

sourceSets.main { java.srcDir("../src") }

application { mainClass.set("com.example.Consumer") }

tasks.named<JavaExec>("run") {
    val components = alone.incoming.resolutionResult.rootComponent.map { root ->
        root.dependencies.filterIsInstance<ResolvedDependencyResult>().flatMap { it.selected.dependencies }.map { it.requested.displayName }
    }
    inputs.property("dependencies", components)
    doFirst { check(components.get().isEmpty()) { "The API for plugins has dependencies: ${components.get()}" } }
}
