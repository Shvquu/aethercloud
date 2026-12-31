rootProject.name = "consumer"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven(providers.gradleProperty("libraries").get()) { content { includeGroup("cloud.aether") } }
    }
}
