plugins { id("aether.published") }

description = "Requests and answers of the AETHER REST API as Java records"

dependencies {
    api(project(":common"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
