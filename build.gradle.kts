import java.security.MessageDigest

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

// Collects everything an operator installs into build/dist.
val dist = tasks.register<Sync>("dist") {
    group = "distribution"
    description = "Builds all installable AETHER artifacts into build/dist."
    from(releases)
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
