# Development

- [Build](#build)
- [Tests](#tests)
- [Dashboard](#dashboard)
- [Load test](#load-test)
- [Without PaperMC's repository](#without-papermcs-repository)
- [Rules for the code](#rules-for-the-code)
- [Virtual threads](#virtual-threads)
- [Changes to the database, protocol and API](#changes-to-the-database-protocol-and-api)
- [SDK](#sdk)
- [Modules](#modules)
- [Releases](#releases)

[ARCHITECTURE.md](ARCHITECTURE.md) explains the parts of the source. How to propose a change is in [CONTRIBUTING.md](../CONTRIBUTING.md).

## Build

Needed: JDK 21, JDK 25 for checks against Minecraft 26, and Node.js 22 for the dashboard. Gradle comes with the repository.

```sh
./gradlew build            # compile and test everything
./gradlew dist             # archives for installation, in build/dist
./gradlew test             # only tests
./gradlew :node:node-agent:test --tests '*NodeAgentTest'
```

Warnings of the compiler are errors. Dependencies and their versions are in `gradle/libs.versions.toml`.

To try things, `./gradlew :tests:e2e:stack` starts a controller, two nodes and some simulated servers in one process, with the dashboard on
<http://localhost:7410> (`admin`, `correct-horse-battery`). Nothing is installed, and everything is gone when it ends.

## Tests

| | |
| --- | --- |
| Unit and integration tests | In each part of the source. Tests with a database use a real PostgreSQL |
| `tests/e2e` | Controller, agents and servers as real processes that speak the real protocols: placement, crashes, lost roots, restarts, players through real Velocity proxies, Cloudflare against a simulated API |
| `./gradlew compatibilityCheck` | Compiles both plugins against every supported version of Paper and Velocity, and checks that the released jar links to each |
| `dashboard/e2e` | The dashboard in a browser, including accessibility |
| `tests/install/run.sh ubuntu:24.04` | Installs with the one command of `scripts/get.sh`, upgrades, updates with `aether update`, backs up, restores and restarts a fresh machine (a container with systemd) |
| `tests/install/tunnel.sh ubuntu:24.04` | Opens a real Cloudflare Tunnel with a random address and uses the dashboard through it. Runs on GitHub when the tunnel changes, and is not required, because it depends on Cloudflare |
| `tests/install/docker.sh` | The same for the container images |
| `tests/libraries/run.sh` | Publishes the libraries to a directory, and uses them from a project with Gradle and one with Maven |

| Variable | |
| --- | --- |
| `AETHER_TEST_DB_URL` | PostgreSQL to use, such as `jdbc:postgresql://localhost/test?user=me&password=secret`. Without it, tests download and start one |
| `AETHER_TEST_REDIS_URL` | Redis for the test of the event relay, which is skipped without it |
| `AETHER_TEST_VELOCITY` | Velocity jars as `3.4.0=/path/a.jar,4.4.2=/path/b.jar`. `scripts/download-velocity.sh` downloads them. Without it, tests with real proxies are skipped |

In most tests a small program takes the place of the Minecraft server, because Minecraft may only be started by someone who has accepted its EULA. It uses the same
connection code as the plugin. The workflow *Real Paper servers* on GitHub starts the real thing, in seven versions from 1.21.1 to 26.3, and backs it up and restores it; whoever starts it
accepts the EULA there.

## Dashboard

```sh
./gradlew :tests:e2e:stack                     # the API
cd dashboard && AETHER_URL=http://localhost:7410 npm run dev
npm run lint && npm run typecheck && npm test
AETHER_URL=http://localhost:7410 npm run e2e    # needs the stack
```

It is a Next.js app that is exported to static files. It uses only the public API.

## Load test

```sh
./gradlew :tests:e2e:load -Pnodes=50 -Pservers=1000 -Pplayers=10000
```

starts a real controller and simulates nodes that report servers and players. It prints how long placement takes, how much processor and memory the controller needs, and
how fast the API answers. Compare it before and after a change of the scheduler, the reconciler or a query.

## Without PaperMC's repository

Paper's and Velocity's APIs come from `repo.papermc.io`. Where that is blocked but GitHub is not, build them from their sources:

```sh
./gradlew -p scripts/platform-apis publish -Psources=<directory with checkouts of Paper and Velocity> -Prepository=$HOME/platform-repo
echo "aether.platformRepo=$HOME/platform-repo" >> ~/.gradle/gradle.properties
```

The versions it knows are at the top of `scripts/platform-apis/build.gradle.kts`.

## Rules for the code

- Nothing pretends. Code that cannot do its job says so with an error that tells the user what to do.
- Blocking work never runs on the main thread of a Minecraft server.
- Every endpoint has `@RequirePermission` or `@Access`; without one, it is refused, and a test fails.
- Changes are written to the audit log and published as events after they were saved.
- Users never supply a command line. Programs are started with a list of arguments, and paths go through `SafePaths`.
- Secrets are encrypted with `SecretBox`, tokens are stored as hashes, and neither appears in `toString`.
- Whatever is opened is closed: threads, processes and connections end when their owner ends.
- A new dependency needs a good reason. Plugins get none that is not relocated.
- Every important part has tests, and a bug gets a test that fails without the fix.

## Virtual threads

Controller and agent use virtual threads. On Java 21, a virtual thread that waits inside `synchronized` holds on to its carrier thread, and there are only as many
of those as processor cores. When all of them wait, the program stands still.

**So: no `synchronized` around anything that can wait**, such as the database, network, files, or other threads. Use `ReentrantLock`. All tests
run with a single carrier thread, where this mistake shows as a test that never ends.

## Changes to the database, protocol and API

Controller, agents and plugins are upgraded one after the other, so neighbouring versions have to work together:

- **Database**: add a new file `V<n>__<what>.sql` in `controller-database/src/main/resources/db/migration` and never change an old one. The previous release must still work with the
  result, because an upgrade can be undone: add columns and tables with defaults, and remove something only a release after its last use.
- **Protocol**: new fields in messages may be missing on the other side. For anything else, raise `Protocol.MAX_VERSION` and keep the old way for a release.
- **REST API**: within `/api/v1`, only add. Tests compare the endpoints, events, permissions and errors with [API.md](API.md).
- **Java APIs** for plugins and modules: do not remove or change methods; new methods of interfaces that others implement get a default.

Update the documentation in the same change. `./gradlew :cli:test -PupdateDocumentation` writes the command reference.

## SDK

```kotlin
implementation("cloud.aether:aether-sdk:VERSION")   // see LIBRARIES.md
```

```java
try (var aether = AetherClient.builder().url("https://cloud.example.com").token(System.getenv("AETHER_TOKEN")).build()) {
    for (var server : aether.servers().list().join()) {
        System.out.println(server.name() + " " + server.state());
    }
    aether.events().on(EventTypes.SERVER_CRASHED, InstanceView.class, server -> notify(server.name() + ": " + server.lastError()));
    aether.groups().scale("BedWars", 10).join();
    aether.groups().edit("BedWars", group -> group.playersPerServer(16).variable("mode", "duels")).join();
    aether.players().broadcast(PlayerMessage.chat("<green>BedWars is open")).join();
}
```

Every call returns a `CompletableFuture`. Errors are `AetherApiException` with the [code of the API](API.md#errors). The connection for events is restored by itself. Several addresses
of controllers can be given, and the one that leads is used.
[`examples/sdk-example`](../examples/sdk-example/src/main/java/com/example/sdk) has two complete programs.

## Modules

A module extends the controller: it reacts to events, offers endpoints, stores data, raises alerts, or influences placement. It is a jar with a descriptor,
`META-INF/aether-module.json`:

```json
{
  "id": "webhook",
  "name": "Webhook notifications",
  "version": "1.0.0",
  "description": "Sends alerts and selected events to a webhook.",
  "main": "com.example.webhook.WebhookModule",
  "apiVersion": 1,
  "permissions": ["modules.webhook.manage"],
  "secrets": ["url"]
}
```

`permissions` begin with `modules.<id>.`. Fields of the configuration that are named in `secrets` are stored encrypted, and the API does not return them.

```java
public final class WebhookModule implements AetherModule {
    @Override
    public void onEnable(ModuleContext context) {
        var config = context.config(Config.class);
        context.onEvent(event -> queue.add(event));                          // must return quickly
        context.repeat("send", Duration.ofSeconds(1), this::send);           // may block
        context.route("POST", "/test", "modules.webhook.manage", request -> Map.of("sent", true));
    }
}
```

| `ModuleContext` | |
| --- | --- |
| `config` | The configuration, as JSON or as a record |
| `cloud` | Reads roots, groups and instances, and changes them |
| `playerAPI`, `serverAPI`, `groupAPI` | Everything about players, servers and groups, see [BRIDGE.md](BRIDGE.md#playerapi-serverapi-and-groupapi). A module has all permissions |
| `documents` | Storage for JSON documents in the database |
| `encrypt`, `decrypt` | For secrets inside documents |
| `route` | Endpoint below `/api/v1/modules/<id>/api` |
| `onEvent`, `publish` | Events of the cloud, and events of your own |
| `repeat` | Regular work |
| `scheduler`, `proxyStrategy` | Preferences for placement, and an order of proxies |
| `alert`, `resolveAlert` | Alerts in the dashboard |

If `onEnable` throws an exception, the module stays off and its message is shown to the administrator. When a module is disabled, the controller ends everything it got from the context; `onDisable`
closes the rest.

Compile against `aether-module-api` from [AETHER's repository](LIBRARIES.md). Copy the jar to `/opt/aether/modules`, restart the controller, and enable the module in the dashboard or with `aether module enable webhook`. A module
runs inside the controller with all its rights, so install only what you trust.
[`examples/module-example`](../examples/module-example/src) is a complete module with tests; `TestModuleContext`, from the test fixtures of
`module-api`, stands in for the controller there; its fields `players`, `servers` and `groups` take your stand-ins for the three APIs.

## Releases

`main` changes only through [pull requests](../CONTRIBUTING.md), so steps 1 and 3 are one each.

1. Move the entries under *Unreleased* in [CHANGELOG.md](../CHANGELOG.md) to the new version, and merge that.
2. Push a tag such as `v1.0.0` on the merged commit.
3. Raise the version in `gradle.properties` to the next one with `-SNAPSHOT`, so that builds of `main` count as newer than the release.

The workflow *Release* then builds and tests everything, installs the result on a fresh machine, and publishes the archives, container images for amd64 and arm64, and the libraries.
`aether-1.0.0.zip` on the page of the release has everything in one file: the directories `controller`, `node` and `cli`, built from the commit of the tag.
Versions follow [Semantic Versioning](https://semver.org) for the REST API, the Java APIs, the command line and the configuration.
A tag with a suffix, such as `v1.0.0-beta.1`, becomes a pre-release.

**A version is published once.** To correct something, raise the number and push a new tag. Do not delete or move the tag of a release: GitHub then takes the release away, `install.sh` and `aether update`
find no download, and the libraries of that version cannot be replaced. The workflow stops at its first step, before it publishes anything, when the version already has a release or libraries.
When a release breaks off after its libraries were published, continue with the next number, too.

The workflow *Libraries* then adds the libraries to the [Maven repository](LIBRARIES.md) on GitHub Pages, as it does with a snapshot after each change of `main`. The repository is the branch `maven`,
which only this workflow writes. `scripts/get.sh` is published there as `install.sh`. In a copy of the project, choose *GitHub Actions* once under *Settings > Pages*, and run the workflow by hand.

To build the same archives yourself: `./gradlew dist -Pversion=1.0.0`, then see `build/dist`.
