plugins { id("aether.published") }

description = "Asynchronous Java client for the AETHER REST and WebSocket API"

dependencies {
    api(project(":api:api-models"))
}
