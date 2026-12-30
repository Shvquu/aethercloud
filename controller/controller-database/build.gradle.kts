plugins { id("aether.java-library"); `java-test-fixtures` }

dependencies {
    api(project(":common"))
    api(project(":api:api-models"))
    api(libs.spring.jdbc)
    implementation(libs.hikari)
    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)
    implementation(libs.postgresql)
    testFixturesApi(platform(libs.spring.boot.bom))
    testFixturesImplementation(libs.embedded.postgres)
    testFixturesImplementation(libs.postgresql)
    testFixturesImplementation(libs.junit.jupiter)
}
