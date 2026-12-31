# Libraries

Your plugins, modules and programs use AETHER through these libraries. They are in a public Maven repository; no account or token is needed.

- [Which library](#which-library)
- [Gradle](#gradle)
- [Maven](#maven)
- [Versions](#versions)

## Which library

| You write | Library | |
| --- | --- | --- |
| a plugin for Paper or Purpur | `aether-bridge-api` | [BRIDGE.md](BRIDGE.md#api-for-plugins) |
| a plugin for Velocity | `aether-proxy-api` | [VELOCITY.md](VELOCITY.md#api-for-plugins) |
| a program that controls the cloud | `aether-sdk` | [DEVELOPMENT.md](DEVELOPMENT.md#sdk) |
| a module for the controller | `aether-module-api` | [DEVELOPMENT.md](DEVELOPMENT.md#modules) |

All of them have the group `cloud.aether` and need Java 21. AETHER provides the two APIs for plugins and the module API while your code runs, so they do
not belong in your jar: use `compileOnly` or `provided`. [PlayerAPI, ServerAPI and GroupAPI](BRIDGE.md#playerapi-serverapi-and-groupapi) come with each of them. The two APIs for plugins bring only
AETHER's own classes: a library that you need, such as one for JSON, is yours to add. The SDK is part of your program.

## Gradle

`build.gradle.kts`:

```kotlin
repositories {
    mavenCentral()
    maven("https://shvquu.github.io/aethercloud")
}

dependencies {
    compileOnly("cloud.aether:aether-bridge-api:VERSION")
}
```

`build.gradle`:

```groovy
repositories {
    mavenCentral()
    maven { url = 'https://shvquu.github.io/aethercloud' }
}

dependencies {
    compileOnly 'cloud.aether:aether-bridge-api:VERSION'
}
```

For the SDK, write `implementation` in place of `compileOnly`. Tests of a module can use a stand-in for the controller:
`testImplementation(testFixtures("cloud.aether:aether-module-api:VERSION"))`.

## Maven

`pom.xml`:

```xml
<repositories>
    <repository>
        <id>aether</id>
        <url>https://shvquu.github.io/aethercloud</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>cloud.aether</groupId>
        <artifactId>aether-bridge-api</artifactId>
        <version>VERSION</version>
        <scope>provided</scope>
    </dependency>
</dependencies>
```

For the SDK, leave out the `scope`. The stand-in for tests of a module is `aether-module-api` with `<classifier>test-fixtures</classifier>` and the scope `test`.

## Versions

`VERSION` is the number of a [release](https://github.com/Shvquu/aethercloud/releases) without the `v`, such as `1.0.0`. Use the version of your network or an older one: newer
versions of AETHER [keep what the libraries offer](DEVELOPMENT.md#changes-to-the-database-protocol-and-api).

To try what is not released yet, use the version in [`gradle.properties`](../gradle.properties), such as `1.1.0-SNAPSHOT`. It is replaced after each change of the
branch `main` that passes all tests. Gradle and Maven look for a new one once a day, or at once with `--refresh-dependencies` and `-U`.

Without the repository, `./gradlew publishToMavenLocal -Pversion=1.0.0` builds the libraries for your own machine.
