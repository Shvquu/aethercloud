// Module builds use the conventions in build-logic/. This file only holds repository-wide tasks.
plugins { base }

// Collects everything an operator installs into build/dist.
val dist = tasks.register<Sync>("dist") {
    group = "distribution"
    description = "Builds all installable AETHER artifacts into build/dist."
    into(layout.buildDirectory.dir("dist"))
}
