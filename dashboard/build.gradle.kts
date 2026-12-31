plugins { base }

// Node.js 22 or later and npm have to be installed. Only the distribution and these tasks need them.
val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"

val install = tasks.register<Exec>("npmInstall") {
    inputs.files("package.json", "package-lock.json")
    outputs.file("node_modules/.package-lock.json")
    environment("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1")
    commandLine(npm, "ci", "--no-audit", "--no-fund")
}

fun Exec.sources() {
    dependsOn(install)
    inputs.files(fileTree(projectDir) { exclude("node_modules", ".next", "out", "build", "test-results", "playwright-report", "next-env.d.ts", "*.tsbuildinfo") })
}

/** The static files that the controller serves. */
val site = tasks.register<Exec>("site") {
    sources()
    outputs.dir("out")
    environment("NEXT_TELEMETRY_DISABLED", "1")
    commandLine(npm, "run", "build")
}

val checks = listOf("lint", "test").map { script ->
    tasks.register<Exec>(script) {
        sources()
        val marker = layout.buildDirectory.file("$script.ok")
        outputs.file(marker)
        commandLine(npm, "run", script)
        doLast { marker.get().asFile.writeText("") }
    }
}

configurations.create("site") { isCanBeResolved = false }
artifacts { add("site", file("out")) { builtBy(site) } }

tasks.assemble { dependsOn(site) }
tasks.check { dependsOn(checks) }
tasks.clean { delete("out", ".next") }
