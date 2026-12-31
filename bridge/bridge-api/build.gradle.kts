plugins { id("aether.published") }

description = "API for plugins on AETHER servers. Provided at runtime by the AETHER-Bridge plugin."

dependencies {
    // PlayerAPI, ServerAPI and GroupAPI with their models. The plugin brings them at runtime, but its other libraries under names of its own:
    // whoever compiled against those would not find them.
    api(project(":api:api-models")) {
        listOf("tools.jackson.core", "tools.jackson.dataformat", "com.fasterxml.jackson.core", "org.slf4j").forEach { exclude(group = it) }
    }
}
