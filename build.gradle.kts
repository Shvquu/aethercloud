import java.security.MessageDigest
import javax.inject.Inject

// Module builds use the conventions in build-logic/. This file only holds repository-wide tasks.
plugins {
    base
    `jvm-ecosystem`
}

val releases = configurations.create("releases") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    listOf(":controller:controller-api", ":node:node-agent", ":cli").forEach {
        releases(project(mapOf("path" to it, "configuration" to "release")))
    }
}

interface Archives {
    @get:Inject
    val operations: ArchiveOperations
}

// Everything in one file: aether-<version>.zip with the unpacked archives as the directories controller, node and cli.
val bundle = tasks.register<Zip>("bundle") {
    group = "distribution"
    description = "Builds one ZIP archive with controller, node agent and command line."
    val name = "aether-$version"
    val archives = objects.newInstance<Archives>().operations
    archiveFileName.set("$name.zip")
    destinationDirectory.set(layout.buildDirectory.dir("bundle"))
    // The archives carry the right permissions, and scripts have to stay executable.
    useFileSystemPermissions()
    includeEmptyDirs = false
    from(releases.elements.map { files -> files.map { it.asFile }.filter { it.name.endsWith(".tar.gz") }.map { archives.tarTree(it) } }) {
        // aether-controller-1.0.0/install.sh becomes aether-1.0.0/controller/install.sh.
        eachFile { path = path.replaceFirst(Regex("^aether-([a-z]+)-[^/]+/"), "$name/$1/") }
    }
    from(layout.projectDirectory) {
        include("CHANGELOG.md", "LICENSE*")
        into(name)
    }
}

// Collects everything an operator installs into build/dist.
val dist = tasks.register<Sync>("dist") {
    group = "distribution"
    description = "Builds all installable AETHER artifacts into build/dist."
    from(releases)
    from(bundle)
    from("deployment/docker/node-entrypoint.sh")
    into(layout.buildDirectory.dir("dist"))
    doLast {
        val sums = destinationDir.listFiles { file -> file.name.endsWith(".gz") || file.name.endsWith(".zip") }!!.sortedBy { it.name }.joinToString("") { file ->
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                generateSequence { input.read(buffer).takeIf { it >= 0 } }.forEach { digest.update(buffer, 0, it) }
            }
            digest.digest().joinToString("") { "%02x".format(it) } + "  " + file.name + "\n"
        }
        destinationDir.resolve("SHA256SUMS").writeText(sums)
    }
}

// The shipped libraries as a lock file, which vulnerability scanners understand: build/runtime-dependencies/gradle.lockfile.
tasks.register("runtimeDependencies") {
    group = "verification"
    description = "Lists all libraries that are part of a release."
    val libraries = objects.setProperty<String>()
    listOf(":controller:controller-api", ":node:node-agent", ":cli", ":sdk", ":modules:cloudflare", ":bridge:bridge-paper", ":proxy:proxy-velocity").forEach { path ->
        val resolved = configurations.create("runtimeOf" + path.replace(':', '_')) {
            isCanBeConsumed = false
            attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
        }
        dependencies.add(resolved.name, project(path))
        dependencies.add(resolved.name, dependencies.platform(libs.spring.boot.bom))
        libraries.addAll(resolved.incoming.resolutionResult.rootComponent.map { root ->
            val seen = linkedSetOf<ResolvedComponentResult>()
            fun visit(component: ResolvedComponentResult) {
                if (seen.add(component)) {
                    component.dependencies.forEach {
                        when (it) {
                            is ResolvedDependencyResult -> visit(it.selected)
                            is UnresolvedDependencyResult -> throw GradleException("Cannot resolve ${it.requested}", it.failure)
                        }
                    }
                }
            }
            visit(root)
            seen.mapNotNull { (it.id as? ModuleComponentIdentifier)?.displayName }
        })
    }
    val file = layout.buildDirectory.file("runtime-dependencies/gradle.lockfile")
    inputs.property("libraries", libraries)
    outputs.file(file)
    doLast {
        file.get().asFile.writeText(libraries.get().sorted().joinToString("") { "$it=runtimeClasspath\n" } + "empty=\n")
    }
}
