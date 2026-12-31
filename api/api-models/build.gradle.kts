plugins { id("aether.published") }

description = "PlayerAPI, ServerAPI and GroupAPI, and the requests and answers of the AETHER REST API as Java records"

dependencies {
    api(project(":common"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
