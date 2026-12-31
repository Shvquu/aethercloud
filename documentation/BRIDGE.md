# AETHER-Bridge

AETHER-Bridge is the plugin that connects a Minecraft server to its node agent. The agent installs it into every Paper and Purpur server, so
there is nothing to set up. It reports when the server is ready, its players, TPS and memory, warns players before a stop, and offers an API to
your own plugins.

It uses only the public API of Paper, supports Folia, and never waits for the network on the main thread. Each release is checked against the
API of Minecraft 1.21 to 1.21.11 and 26.1 to 26.3.

- [In the game](#in-the-game)
- [Settings](#settings)
- [API for plugins](#api-for-plugins)
- [Events](#events)
- [Messages between servers](#messages-between-servers)
- [Tests](#tests)

## In the game

`/aether` shows how the server is connected. It needs the permission `aether.command`, which operators have.

On a server that players join [directly](CONFIGURATION.md#groups), without a proxy, the plugin also keeps players out during maintenance, except
operators and players on the whitelist. Behind proxies, [AETHER-Proxy](VELOCITY.md) does that.

A server that was not started by AETHER can have the plugin installed. It then says so in the log and does nothing else.

## Settings

`plugins/AETHER-Bridge/config.yml`. Texts use [MiniMessage](https://docs.papermc.io/adventure/minimessage/format/). To change them for a group, put the
file into a [template](CONFIGURATION.md#templates).

| Setting | Default | |
| --- | --- | --- |
| `stop-delay-seconds` | `3` | How long players can read the message before they are moved; 0 to 8 |
| `messages.stopping` | `<server> is restarting. You will be moved to another server.` | `<server>` and `<reason>` are replaced |
| `messages.maintenance` | `This server is in maintenance. Please try again later.` | For servers without a proxy |

## API for plugins

```kotlin
repositories {
    maven("https://maven.pkg.github.com/Shvquu/aethercloud") { credentials(PasswordCredentials::class) }
}
dependencies {
    compileOnly("cloud.aether:aether-bridge-api:VERSION")
}
```

GitHub Packages asks for a GitHub account and a token with `read:packages` even for public packages. Or build the library yourself:
`./gradlew :bridge:bridge-api:publishToMavenLocal`.

In `plugin.yml`: `depend: [AETHER-Bridge]`, or `softdepend` and a check of `AetherAPI.isAvailable()`.

```java
AetherAPI aether = AetherAPI.getInstance();

CloudServer me = aether.getServerManager().getCurrentServer();           // Lobby-1
List<CloudServer> games = aether.getServerManager().getServers("BedWars");
int online = aether.getPlayerManager().getNetworkPlayerCount();
String mode = aether.getServerManager().getMetadata().get("mode");       // a variable of the group

// The player's proxy moves them; the best server of the group is chosen by its routing strategy.
aether.getPlayerManager().connectToGroup(player.getUniqueId(), "BedWars");
```

Every method can be called from any thread and returns at once: information comes from a local copy that the node agent keeps current.

| Manager | |
| --- | --- |
| `ServerManager` | This server, all running servers, groups, metadata |
| `PlayerManager` | Player numbers of the network, sending players of this server elsewhere |
| `EventManager` | [Events](#events) |
| `CloudManager` | State of the connection, [messages](#messages-between-servers) |
| `ServiceManager` | Services that plugins on the same server offer each other |

Subscriptions end by themselves when your plugin is disabled.

## Events

```java
aether.getEventManager().subscribeSync(ServerOnlineEvent.class, event -> sign.update(event.server()));
```

`subscribe` calls the handler on its own thread, where it may take its time; `subscribeSync` calls it on the main thread. Subscribe to
`AetherEvent` for all of them.

| Event | Fields | When |
| --- | --- | --- |
| `ServerOnlineEvent` | `server` | A server started and accepts players |
| `ServerOfflineEvent` | `server` | A server stops, crashed or lost its root |
| `ServerUpdatedEvent` | `previous`, `server` | Players, load or maintenance of a server changed |
| `ServerStoppingEvent` | `reason` | This server is about to stop. Players are still here, so save what belongs to them |
| `MetadataChangedEvent` | `maintenance`, `metadata` | Variables of the group or the maintenance of this server changed |
| `ConnectionChangedEvent` | `connected` | The connection to the node agent was lost or is back |

`CloudServer` has `id`, `name`, `group`, `players`, `maxPlayers`, `load` (percent), `maintenance` and `minecraftVersion`.

## Messages between servers

```java
CloudManager cloud = aether.getCloudManager();
cloud.receive("party", message -> handle(message.sourceId(), message.payload()));
cloud.publish("party", MessageTarget.group("Lobby"), "{\"invite\":\"Alex\"}");
```

A message goes to all servers and proxies, to a group, or to one server, and has up to 60,000 characters. Messages are notifications: they
are not stored, and a server that is offline at that moment does not get them. Keep data that matters in a database, and send a message to
say that it has changed. The sender is verified by the node agents. Any plugin on any server of the network can send on any channel, so
check the content as you would check other input.

## Tests

In unit tests, `AetherProvider.set(yourFake)` replaces the implementation behind `AetherAPI.getInstance()`.
