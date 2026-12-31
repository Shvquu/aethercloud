// Libraries that others build against, see documentation/LIBRARIES.md. libraries.yml publishes them to a Maven repository on GitHub Pages,
// and release.yml also to the GitHub packages of the repository.
plugins {
    id("aether.java-library")
    `maven-publish`
}

java {
    withSourcesJar()
    withJavadocJar()
}

tasks.withType<Jar>().configureEach {
    metaInf { from(rootProject.layout.projectDirectory.file("LICENSE")) }
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

// Gradle finds test fixtures by the name of the published library, which is not the name of the project.
plugins.withId("java-test-fixtures") {
    listOf("testFixturesApiElements", "testFixturesRuntimeElements").forEach {
        configurations.named(it) { outgoing.capability("$group:aether-${project.name}-test-fixtures:$version") }
    }
}

publishing {
    publications.create<MavenPublication>("library") {
        from(components["java"])
        artifactId = "aether-" + project.name
        // Consumers get the versions that this build has chosen.
        versionMapping {
            usage("java-api") { fromResolutionOf("runtimeClasspath") }
            usage("java-runtime") { fromResolutionResult() }
        }
        pom {
            name.set("AETHER " + project.name)
            description.set(provider { project.description })
            url.set("https://github.com/Shvquu/aethercloud")
            licenses {
                license {
                    name.set("MIT")
                    url.set("https://github.com/Shvquu/aethercloud/blob/main/LICENSE")
                }
            }
            scm {
                url.set("https://github.com/Shvquu/aethercloud")
                connection.set("scm:git:https://github.com/Shvquu/aethercloud.git")
            }
        }
    }
    repositories {
        // Used by scripts/publish-libraries.sh.
        providers.gradleProperty("aether.libraries").orNull?.let { path ->
            maven {
                name = "directory"
                url = uri(path)
            }
        }
        maven {
            name = "github"
            url = uri("https://maven.pkg.github.com/" + providers.environmentVariable("GITHUB_REPOSITORY").getOrElse("Shvquu/aethercloud"))
            credentials {
                username = providers.environmentVariable("GITHUB_ACTOR").orNull
                password = providers.environmentVariable("GITHUB_TOKEN").orNull
            }
        }
    }
}
