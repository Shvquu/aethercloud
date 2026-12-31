plugins { id("aether.published") }

description = "API for plugins on AETHER servers. Provided at runtime by the AETHER-Bridge plugin."

dependencies {
    // PlayerAPI, ServerAPI and GroupAPI with their models. The plugin brings them, too.
    api(project(":api:api-models"))
}
