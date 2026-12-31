import java.security.MessageDigest

// Module builds use the conventions in build-logic/. This file only holds repository-wide tasks.
plugins { base }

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
