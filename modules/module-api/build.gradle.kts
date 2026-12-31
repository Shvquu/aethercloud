plugins {
    id("aether.java-library")
    `java-test-fixtures`
}

description = "API for AETHER controller modules, with a stand-in controller for their tests as test fixtures"

// Everything a controller module compiles against. It must stay free of controller internals.
dependencies {
    api(project(":common"))
    api(project(":api:api-models"))
    api(libs.slf4j.api)
}

dependencies { "testFixturesImplementation"(platform(libs.spring.boot.bom)) }
