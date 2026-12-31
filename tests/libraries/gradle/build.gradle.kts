plugins { application }

val aether = providers.gradleProperty("aether").get()

// The API for plugins promises to bring no libraries of others: at runtime they have other names, or are not there.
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

// A plugin that has only the API to compile against.
sourceSets.create("plugin") {
    java.srcDir("../plugin")
    compileClasspath = alone
}
tasks.named<JavaCompile>("compilePluginJava") { options.compilerArgs.add("-Werror") }

tasks.named<JavaExec>("run") {
    dependsOn("compilePluginJava")
    val others = alone.incoming.artifacts.resolvedArtifacts.map { all ->
        all.map { it.id.componentIdentifier.displayName }.filter { !it.startsWith("cloud.aether:") }
    }
    inputs.property("dependencies", others)
    doFirst { check(others.get().isEmpty()) { "The API for plugins has dependencies: ${others.get()}" } }
}
