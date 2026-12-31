import cloud.aether.gradle.LinkCheck
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// Plugins for Paper and Velocity: one jar with everything the platform does not provide.
plugins {
    id("aether.java-library")
    id("com.gradleup.shadow")
}

tasks.named<ShadowJar>("shadowJar") {
    archiveClassifier.set("")
    archiveVersion.set("")
    // Other plugins and the platform bring their own versions of these.
    relocate("tools.jackson", "cloud.aether.libs.jackson")
    relocate("com.fasterxml.jackson", "cloud.aether.libs.jacksonannotations")
    dependencies {
        exclude(dependency("org.slf4j:.*"))
        // Only used to read configuration files of controller and node.
        exclude(dependency("org.snakeyaml:.*"))
        exclude(dependency("org.yaml:.*"))
        exclude(dependency("tools.jackson.dataformat:.*"))
    }
    exclude("META-INF/maven/**", "META-INF/versions/*/module-info.class", "module-info.class", "META-INF/LICENSE*", "META-INF/NOTICE*")
    mergeServiceFiles()
}

tasks.named("jar") { enabled = false }
tasks.named("assemble") { dependsOn("shadowJar") }

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

/** Version of a platform API, which a build without access to all of them can override, see DEVELOPMENT.md. */
fun platformApi(alias: String): Provider<String> = providers.gradleProperty("aether.$alias").map { version ->
    libs.findLibrary(alias).get().get().module.toString() + ":" + version
}.orElse(libs.findLibrary(alias).get().map { it.toString() })
extensions.add("platformApi", ::platformApi)

/**
 * Compiles the plugin against each supported version of the platform, and checks that the shipped classes link against it.
 * The versions are in gradle.properties as {@code aether.compatibility.<alias>}.
 */
val compatibilityCheck = tasks.register("compatibilityCheck") {
    group = "verification"
    description = "Checks the plugin against every supported version of the platform API."
}

fun checkCompatibility(alias: String) {
    val module = libs.findLibrary(alias).get().get().module.toString()
    val main = extensions.getByType<SourceSetContainer>()["main"]
    providers.gradleProperty("aether.compatibility.$alias").get().split(",").map(String::trim).forEach { version ->
        val name = version.replace(Regex("(-R0.1)?-SNAPSHOT|\\.build\\..*"), "").replace(Regex("[^A-Za-z0-9]"), "_")
        val api = configurations.create("compatibility_$name") {
            isCanBeConsumed = false
            attributes {
                attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
                // The API of newer versions targets a newer Java than the plugin does.
                attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25)
            }
        }
        dependencies.add(api.name, "$module:$version")
        val compile = tasks.register<JavaCompile>("compileAgainst_$name") {
            source(main.java)
            classpath = files(api, configurations.named("runtimeClasspath"))
            destinationDirectory.set(layout.buildDirectory.dir("compatibility/$name/classes"))
            javaCompiler.set(project.the<JavaToolchainService>().compilerFor { languageVersion.set(JavaLanguageVersion.of(25)) })
            options.compilerArgs.clear()
            options.compilerArgs.addAll(listOf("-parameters", "-Xlint:removal"))
        }
        val link = tasks.register<LinkCheck>("linkAgainst_$name") {
            classes.from(main.output.classesDirs)
            platform.from(api)
            report.set(layout.buildDirectory.file("compatibility/$name/link.txt"))
        }
        compatibilityCheck.configure { dependsOn(compile, link) }
    }
}
extensions.add("checkCompatibility", ::checkCompatibility)
