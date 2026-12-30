plugins { id("aether.java-library") }

dependencies {
    api(project(":common"))
    api("com.fasterxml.jackson.core:jackson-annotations")
}
