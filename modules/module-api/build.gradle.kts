plugins { id("aether.java-library") }

// Everything a controller module compiles against. It must stay free of controller internals.
dependencies {
    api(project(":common"))
    api(project(":api:api-models"))
    api(libs.slf4j.api)
}
