// Programs that are released as an archive with start scripts.
plugins {
    application
}

val versionFile = tasks.register("versionFile") {
    val version = project.version.toString()
    val file = layout.buildDirectory.file("release/VERSION")
    inputs.property("version", version)
    outputs.file(file)
    doLast { file.get().asFile.writeText(version + "\n") }
}

distributions.main {
    contents {
        from(versionFile)
        from(rootProject.layout.projectDirectory.file("LICENSE"))
    }
}

// A short command line: java takes every jar in lib.
tasks.startScripts { classpath = files("*") }

tasks.distTar {
    compression = Compression.GZIP
    archiveExtension.set("tar.gz")
}

// What the root project collects in build/dist.
configurations.create("release") { isCanBeResolved = false }
artifacts { add("release", tasks.distTar) }
