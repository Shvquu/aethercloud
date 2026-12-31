plugins { id("aether.java-library") }

dependencies {
    testImplementation(project(":controller:controller-api"))
    testImplementation(project(":controller:controller-network"))
    testImplementation(project(":sdk"))
    testImplementation(project(":cli"))
    testImplementation(testFixtures(project(":controller:controller-database")))
    testImplementation(project(":node:node-agent"))
    testImplementation(project(":link:link-client"))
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

tasks.test {
    val paths = velocityPaths.mapValues { objects.fileCollection().from(it.value) }
    val plugin = objects.fileCollection().from(proxyPlugin)
    paths.values.forEach { inputs.files(it).withNormalizer(ClasspathNormalizer::class) }
    inputs.files(plugin).withNormalizer(ClasspathNormalizer::class)
    environment("AETHER_TEST_VELOCITY", providers.environmentVariable("AETHER_TEST_VELOCITY").getOrElse(""))
    jvmArgumentProviders.add {
        paths.map { "-Dvelocity.${it.key}=${it.value.asPath}" } + "-Daether.proxyPlugin=${plugin.singleFile}"
    }
}

configurations.testRuntimeClasspath { exclude(group = "org.slf4j", module = "slf4j-nop") }
