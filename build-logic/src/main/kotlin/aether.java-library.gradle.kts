import org.gradle.api.artifacts.VersionCatalogsExtension

plugins {
    `java-library`
}

group = providers.gradleProperty("group").get()
version = providers.gradleProperty("version").get()

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

java {
    // Java 21 is the platform baseline: it is the minimum for Minecraft 1.21.x and runs on newer JVMs too.
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

base.archivesName.set("aether-" + project.name)

dependencies {
    val bom = platform(libs.findLibrary("spring-boot-bom").get())
    implementation(bom)
    annotationProcessor(bom)
    testImplementation(bom)
    testRuntimeOnly(bom)
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testImplementation(libs.findLibrary("assertj").get())
    testRuntimeOnly(libs.findLibrary("junit-launcher").get())
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial,-classfile,-this-escape,-try", "-Werror"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // One carrier thread for all virtual threads: code that blocks inside a monitor on Java 21 fails here instead of on a busy machine.
    systemProperty("jdk.virtualThreadScheduler.parallelism", 1)
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Integration tests use this server when set and an embedded PostgreSQL otherwise.
    environment("AETHER_TEST_DB_URL", providers.environmentVariable("AETHER_TEST_DB_URL").getOrElse(""))
    environment("AETHER_TEST_REDIS_URL", providers.environmentVariable("AETHER_TEST_REDIS_URL").getOrElse(""))
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
