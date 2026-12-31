// Builds the Paper and Velocity API jars from checkouts of their public source into a Maven repository, for environments that
// can reach GitHub and Maven Central but not repo.papermc.io. See DEVELOPMENT.md.
//
//   ./gradlew -p scripts/platform-apis publish -Psources=<directory with the checkouts> -Prepository=<target>
val sources = file(providers.gradleProperty("sources").get())
val repository = file(providers.gradleProperty("repository").get())

data class Paper(val api: String, val java: Int, val adventure: String, val slf4j: String, val log4j: String, val checker: String, val chat: String,
                 val fastutil: String, val gson: String = "2.13.2")

val papers = mapOf(
    "1.21.4" to Paper("1.21.4-R0.1-SNAPSHOT", 21, "4.20.0", "2.0.9", "2.17.1", "3.33.0", "1.20-R0.2", "8.5.15"),
    "1.21.8" to Paper("1.21.8-R0.1-SNAPSHOT", 21, "4.24.0", "2.0.16", "2.24.1", "3.49.2", "1.21-R0.2", "8.5.15"),
    "1.21.11" to Paper("1.21.11-R0.1-SNAPSHOT", 21, "4.26.1", "2.0.16", "2.24.1", "3.49.2", "1.21-R0.2", "8.5.15"),
    "26.1.2" to Paper("26.1.2.build.0-source", 25, "4.26.1", "2.0.17", "2.25.2", "3.49.2", "1.21-R0.2", "8.5.18"),
    "26.2" to Paper("26.2.build.0-source", 25, "5.2.0", "2.0.17", "2.26.0", "4.2.3", "1.21-R0.2", "8.5.18", "2.14.0"),
    "26.3" to Paper("26.3.build.0-source", 25, "5.2.0", "2.0.17", "2.26.0", "4.2.3", "1.21-R0.2", "8.5.18", "2.14.0"),
)

subprojects {
    apply(plugin = "java-library")
    apply(plugin = "maven-publish")
    repositories { mavenCentral() }
    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.isWarnings = false
        options.compilerArgs.add("-Xlint:none")
    }
    val directory = if (name == "velocity-4.4.2") "velocity" else name
    fun java(vararg paths: String) = the<SourceSetContainer>()["main"].java.setSrcDirs(paths.map { sources.resolve("$directory/$it") })
    val api = configurations.getByName("api")
    val compileOnly = configurations.getByName("compileOnly")
    fun JavaCompile.java(version: Int) = javaCompiler.set(project.the<JavaToolchainService>().compilerFor { languageVersion.set(JavaLanguageVersion.of(version)) })
    fun DependencyHandlerScope.adventure(version: String) {
        api(platform("net.kyori:adventure-bom:$version"))
        listOf("api", "text-minimessage", "text-serializer-gson", "text-serializer-legacy", "text-serializer-plain", "text-logger-slf4j")
            .forEach { api("net.kyori:adventure-$it") }
    }
    when {
        // The proxy itself, for the end-to-end test. Not a release: without the Configurate 3 classes for old plugins.
        name.startsWith("proxy-") -> {
            val four = name == "proxy-4.4.2"
            val checkout = sources.resolve(if (four) "velocity" else "velocity-3.4.0")
            // Crumple and Pearl are libraries of PaperMC that Velocity 4 uses. Without native libraries Crumple uses plain Java.
            val parts = listOf("proxy", "native", "proxy/log4j2-plugin").map { checkout.resolve(it) } +
                if (four) listOf("crumple", "pearl/pearl-console", "pearl/pearl-console-log4j").map { sources.resolve(it) } else listOf()
            the<SourceSetContainer>()["main"].java.setSrcDirs(parts.map { it.resolve("src/main/java") }.filter { it.exists() })
            the<SourceSetContainer>()["main"].java.exclude("**/module-info.java")
            the<SourceSetContainer>()["main"].resources.setSrcDirs(listOf("proxy", "native").map { checkout.resolve("$it/src/main/resources") }.filter { it.exists() })
            group = "com.velocitypowered"
            version = if (four) "4.4.2-SNAPSHOT" else "3.4.0-SNAPSHOT"
            val log4j = if (four) "2.26.1" else "2.24.3"
            val netty = if (four) "4.2.22.Final" else "4.2.7.Final"
            dependencies {
                api(project(if (four) ":velocity-4.4.2" else ":velocity-3.4.0"))
                listOf("api", "core", "slf4j2-impl", "iostreams", "jul").forEach { api("org.apache.logging.log4j:log4j-$it:$log4j") }
                listOf("codec", "codec-haproxy", "codec-http", "handler", "transport-native-epoll", "transport-native-kqueue", "transport-native-io_uring")
                    .forEach { api("io.netty:netty-$it:$netty") }
                api("net.sf.jopt-simple:jopt-simple:5.0.4")
                api("com.lmax:disruptor:4.0.0")
                api("it.unimi.dsi:fastutil:8.5.18")
                api("net.kyori:ansi:1.1.1")
                api("net.kyori:adventure-text-serializer-json-legacy-impl:" + if (four) "5.2.0" else "4.26.1")
                api("com.spotify:completable-futures:0.3.6")
                api("com.electronwill.night-config:toml:" + if (four) "3.9.0" else "3.6.7")
                api("org.bstats:bstats-base:" + if (four) "3.2.1" else "3.0.3")
                api("org.lanternpowered:lmbda:" + if (four) "3.0.0" else "2.0.0")
                api("org.ow2.asm:asm:9.11.1")
                listOf("flare", "flare-fastutil").forEach { api("space.vectrix.flare:$it:2.0.1") }
                if (four) {
                    api("org.jline:jline-reader:4.7.1")
                    api("org.jline:jline-terminal-ffm:4.7.1")
                } else {
                    api("net.kyori:adventure-platform-facet:4.3.4")
                    api("net.minecrell:terminalconsoleappender:1.3.0")
                    api("org.jline:jline-terminal-jansi:3.30.2")
                }
                compileOnly("com.github.spotbugs:spotbugs-annotations:4.9.3")
                compileOnly("com.google.auto.service:auto-service-annotations:1.1.1")
                add("annotationProcessor", "com.google.auto.service:auto-service:1.1.1")
                add("annotationProcessor", "org.apache.logging.log4j:log4j-core:$log4j")
            }
            extensions.configure<JavaPluginExtension> { modularity.inferModulePath.set(false) }
            tasks.withType<JavaCompile>().configureEach {
                options.sourcepath = files()
                if (four) java(25)
            }
        }
        name.endsWith("brigadier") -> {
            java("src/main/java")
            group = if (name == "brigadier") "com.mojang" else "com.velocitypowered"
            version = if (name == "brigadier") "1.3.10" else "1.0.0-SNAPSHOT"
        }
        name.startsWith("velocity") -> {
            val four = name.startsWith("velocity-4")
            java("api/src/main/java")
            the<SourceSetContainer>()["main"].java.srcDir(sources.resolve("$directory/api/src/ap/java"))
            group = "com.velocitypowered"
            version = if (four) "4.4.2-SNAPSHOT" else "3.4.0-SNAPSHOT"
            dependencies {
                adventure(if (four) "5.2.0" else "4.26.1")
                api("net.kyori:adventure-text-serializer-ansi")
                api(project(":velocity-brigadier"))
                api("org.jspecify:jspecify:1.0.0")
                api("com.google.code.gson:gson:" + if (four) "2.14.0" else "2.10.1")
                api("com.google.guava:guava:" + if (four) "33.6.0-jre" else "25.1-jre")
                api("com.moandjiezana.toml:toml4j:0.7.2")
                api("org.yaml:snakeyaml:" + if (four) "2.2" else "1.33")
                api("org.slf4j:slf4j-api:2.0.17")
                api("com.google.inject:guice:" + if (four) "7.0.0" else "6.0.0")
                api("org.checkerframework:checker-qual:" + if (four) "4.2.3" else "3.42.0")
                listOf("hocon", "yaml", "gson").forEach { api("org.spongepowered:configurate-$it:" + if (four) "4.2.0" else "4.1.2") }
                api("com.github.ben-manes.caffeine:caffeine:3.1.8")
                compileOnly("com.google.auto.service:auto-service-annotations:1.1.1")
            }
            tasks.withType<JavaCompile>().configureEach {
                // The annotation processor of the API is part of its own sources.
                options.compilerArgs.add("-proc:none")
                if (four) java(25)
            }
        }
        else -> {
            val paper = papers.getValue(name.removePrefix("paper-"))
            java("paper-api/src/main/java", "paper-api/src/generated/java")
            group = "io.papermc.paper"
            version = paper.api
            dependencies {
                adventure(paper.adventure)
                api(project(":brigadier"))
                api("com.google.guava:guava:33.5.0-jre")
                api("com.google.code.gson:gson:${paper.gson}")
                api("org.yaml:snakeyaml:2.2")
                api("org.joml:joml:1.10.8") { isTransitive = false }
                api("com.googlecode.json-simple:json-simple:1.1.1") { isTransitive = false }
                api("it.unimi.dsi:fastutil:${paper.fastutil}")
                api("org.apache.logging.log4j:log4j-api:${paper.log4j}")
                api("org.slf4j:slf4j-api:${paper.slf4j}")
                api("net.md-5:bungeecord-chat:${paper.chat}") { exclude("com.google.guava", "guava") }
                api("org.apache.maven:maven-resolver-provider:3.9.6")
                api("org.jspecify:jspecify:1.0.0")
                compileOnly("org.apache.maven.resolver:maven-resolver-connector-basic:1.9.18")
                compileOnly("org.apache.maven.resolver:maven-resolver-transport-http:1.9.18")
                compileOnly("org.jetbrains:annotations:26.0.2")
                api("org.checkerframework:checker-qual:${paper.checker}")
            }
            tasks.withType<JavaCompile>().configureEach {
                java(paper.java)
            }
        }
    }
    val artifact = if (name.endsWith("brigadier")) name else if (name.startsWith("proxy-")) "velocity-proxy" else name.substringBefore("-") + "-api"
    extensions.configure<PublishingExtension> {
        repositories.maven { url = uri(repository) }
        publications.create<MavenPublication>("api") {
            from(components["java"])
            artifactId = artifact
        }
    }
    // Compiled for Java 25 they still have to be usable from builds that target Java 21.
    tasks.withType<GenerateModuleMetadata>().configureEach { enabled = false }
}
