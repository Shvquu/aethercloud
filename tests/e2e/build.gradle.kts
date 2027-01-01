plugins { id("aether.java-library") }

dependencies {
    testImplementation(project(":controller:controller-api"))
    testImplementation(project(":controller:controller-network"))
    testImplementation(project(":sdk"))
    testImplementation(project(":cli"))
    testImplementation(testFixtures(project(":controller:controller-database")))
    testImplementation(project(":node:node-agent"))
    testImplementation(project(":link:link-client"))
    testImplementation(testFixtures(project(":modules:cloudflare")))
    testImplementation(libs.picocli)
    testImplementation("org.springframework:spring-context")
    testRuntimeOnly(libs.logback)
}
// Real Velocity proxies for VelocityTest: the ones built by scripts/platform-apis, or jars named by AETHER_TEST_VELOCITY.
val velocityVersions = if (providers.gradleProperty("aether.platformRepo").isPresent) listOf("3.4.0", "4.4.2") else listOf()
val velocityPaths = velocityVersions.associateWith { version ->
    val name = "velocity_" + version.replace('.', '_')
    configurations.create(name) {
        isCanBeConsumed = false
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
        }
    }.also { dependencies.add(name, "com.velocitypowered:velocity-proxy:$version-SNAPSHOT") }
}
val proxyPlugin = configurations.create("proxyPlugin") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies { proxyPlugin(project(mapOf("path" to ":proxy:proxy-velocity", "configuration" to "shadow"))) }

// Gives a player of VelocityTest a permission, as a permissions plugin would.
val permissionsPlugin = sourceSets.create("permissionsPlugin")
dependencies { permissionsPlugin.compileOnlyConfigurationName(libs.velocity.api) }
val permissionsJar = tasks.register<Jar>("permissionsJar") {
    archiveBaseName.set("permissions")
    from(permissionsPlugin.output)
}

// The bundled controller modules, laid out as in an installation.
val bundledModules = configurations.create("bundledModules") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies { bundledModules(project(":modules:cloudflare")) }
val modules = tasks.register<Sync>("modules") {
    from(bundledModules)
    into(layout.buildDirectory.dir("modules"))
}

tasks.test {
    // For DocumentationTest.
    inputs.files(rootProject.fileTree("documentation"), rootProject.fileTree(".") { include("*.md") }).withPathSensitivity(PathSensitivity.RELATIVE)
    val moduleDirectory = files(modules)
    inputs.files(moduleDirectory).withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add { listOf("-Daether.modules=${moduleDirectory.singleFile}") }
    val paths = velocityPaths.mapValues { objects.fileCollection().from(it.value) }
    val plugin = objects.fileCollection().from(proxyPlugin)
    paths.values.forEach { inputs.files(it).withNormalizer(ClasspathNormalizer::class) }
    inputs.files(plugin).withNormalizer(ClasspathNormalizer::class)
    val permissions = files(permissionsJar)
    inputs.files(permissions).withNormalizer(ClasspathNormalizer::class)
    environment("AETHER_TEST_VELOCITY", providers.environmentVariable("AETHER_TEST_VELOCITY").getOrElse(""))
    jvmArgumentProviders.add {
        paths.map { "-Dvelocity.${it.key}=${it.value.asPath}" } + "-Daether.proxyPlugin=${plugin.singleFile}" + "-Daether.permissionsPlugin=${permissions.singleFile}"
    }
}

configurations.testRuntimeClasspath { exclude(group = "org.slf4j", module = "slf4j-nop") }

// Runs an installation for the browser tests in dashboard/e2e: ./gradlew :tests:e2e:stack
tasks.register<JavaExec>("stack") {
    dependsOn(":dashboard:site", modules)
    description = "Runs a controller, two nodes and several instances until it is stopped."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "cloud.aether.e2e.Stack"
    args(providers.gradleProperty("port").getOrElse("7410"), layout.settingsDirectory.dir("dashboard/out").asFile.path,
        layout.buildDirectory.dir("modules").get().asFile.path)
}

// Measures a controller with simulated nodes: ./gradlew :tests:e2e:load -Pnodes=50 -Pservers=1000 -Pplayers=10000
tasks.register<JavaExec>("load") {
    description = "Measures a controller with many simulated nodes, servers and players."
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "cloud.aether.e2e.LoadTest"
    args(listOf("nodes" to "20", "servers" to "500", "players" to "5000").map { providers.gradleProperty(it.first).getOrElse(it.second) })
}
