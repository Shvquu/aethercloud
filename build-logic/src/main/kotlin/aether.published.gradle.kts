// Libraries that others build against. They are published to the GitHub packages of the repository, see release.yml.
plugins {
    id("aether.java-library")
    `maven-publish`
}

java {
    withSourcesJar()
    withJavadocJar()
}

tasks.withType<Javadoc>().configureEach {
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}

publishing {
    publications.create<MavenPublication>("library") {
        from(components["java"])
        artifactId = "aether-" + project.name
        // The Spring Boot platform only chooses versions for the build; consumers get the chosen ones.
        versionMapping {
            usage("java-api") { fromResolutionOf("runtimeClasspath") }
            usage("java-runtime") { fromResolutionResult() }
        }
        pom {
            name.set("AETHER " + project.name)
            description.set(provider { project.description })
        }
    }
    repositories {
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
