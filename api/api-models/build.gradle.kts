plugins { id("aether.published") }

dependencies {
    api(project(":common"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
