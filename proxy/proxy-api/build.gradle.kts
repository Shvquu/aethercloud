plugins { id("aether.published") }

description = "API for plugins on AETHER proxies. Provided at runtime by the AETHER-Proxy plugin."

dependencies {
    // PlayerAPI, ServerAPI and GroupAPI with their models. The plugin brings them, too.
    api(project(":api:api-models"))
}
