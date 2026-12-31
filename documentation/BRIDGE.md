# AETHER-Bridge

AETHER-Bridge is the plugin that connects a Minecraft server to its node agent. The agent installs it into every Paper and Purpur server, so
there is nothing to set up. It reports when the server is ready, its players, TPS and memory, warns players before a stop, and offers an API to
your own plugins.

It uses only the public API of Paper, supports Folia, and never waits for the network on the main thread. Each release is checked against the
API of Minecraft 1.21 to 1.21.11 and 26.1 to 26.3.

- [In the game](#in-the-game)
- [Settings](#settings)
- [API for plugins](#api-for-plugins)
- [PlayerAPI, ServerAPI and GroupAPI](#playerapi-serverapi-and-groupapi)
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
    maven("https://shvquu.github.io/aethercloud")
}
dependencies {
    compileOnly("cloud.aether:aether-bridge-api:VERSION")
}
```

[LIBRARIES.md](LIBRARIES.md) has the same for Maven, and the versions.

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

Every method of the managers can be called from any thread and returns at once: information comes from a local copy that the node agent keeps current.

| Manager | |
| --- | --- |
| `ServerManager` | This server, all running servers, groups, metadata |
| `PlayerManager` | Player numbers of the network, sending players of this server elsewhere |
| `EventManager` | [Events](#events) |
| `CloudManager` | State of the connection, [messages](#messages-between-servers) |
| `ServiceManager` | Services that plugins on the same server offer each other |

Subscriptions end by themselves when your plugin is disabled.

## PlayerAPI, ServerAPI and GroupAPI

These three reach the whole network and can change everything a group contains. They are the same on servers, on proxies and in
[modules](DEVELOPMENT.md#modules):

```java
PlayerAPI players = aether.getPlayerAPI();
players.sendToGroup("Alex", "BedWars");
players.broadcastToGroup("Lobby", PlayerMessage.title("<gold>Event", "It begins now"));

ServerAPI servers = aether.getServerAPI();
servers.create("BedWars").thenAccept(server -> getLogger().info(server.name() + " is starting"));
servers.setMaintenance("BedWars-3", true);

GroupAPI groups = aether.getGroupAPI();
groups.edit("BedWars", group -> group.instances(4, 20).autoScaling(75, 20).variable("mode", "duels")
    .maintenance(false).message("kicked", "<red>Game over: <reason>"));
groups.create(GroupBuilder.server("Event", "26.3").instances(1, 5).memory(1024, 3072).templates("Global", "Event").build());
```

| | Reads | Changes |
| --- | --- | --- |
| `PlayerAPI` | Who is online, on a server or in a group; past visits | Send to a server or group, kick, messages in the chat, above the hotbar and as title |
| `ServerAPI` | Servers and proxies with state and usage, console, backups | Create, start, stop, restart, delete, maintenance, resources, console commands, backups |
| `GroupAPI` | Server and proxy groups | Create, change and delete, with [every setting](CONFIGURATION.md#groups): size, scaling, templates, variables, routing, maintenance, messages, tab list, server list and more |

The controller carries out each call, so every method returns a `CompletableFuture`. It completes on another thread: go back to the main thread
before you touch the world or players, and never wait for it with `join()` on the main thread. Errors are an `AetherException` with one of the
[codes of the API](API.md#errors), inside a `CompletionException`. While the controller is away, calls fail with `NODE_UNAVAILABLE`. For
information that you need often, such as on a scoreboard, use `ServerManager` and `PlayerManager`, which answer at once.

`edit` sends only what you change. Settings that somebody else changes at the same moment stay.

### Permissions of plugins

What plugins may do is a setting of the group their server belongs to, `plugin-permissions`. By default they can only read players and servers:

```yaml
name: Lobby
plugin-permissions: [players.*, instances.*, groups.read]
```

| Permission | Allows |
| --- | --- |
| `players.read`, `players.write` | `PlayerAPI`: reading; everything else. `players.read` is a default |
| `instances.read`, `instances.write` | `ServerAPI`: reading; creating, starting, stopping, deleting and changing. `instances.read` is a default |
| `instances.console` | Console commands and output of all servers |
| `instances.backups` | Making backups |
| `groups.read` | Reading groups. Their variables can contain passwords |
| `groups.write` | Changing groups. This decides what runs on the root servers |

They apply at once, without a restart, to all plugins on all servers of the group. Without the permission, a call fails with `FORBIDDEN` and says which one is missing.
`edit` needs both permissions for groups. Changes are in the [audit log](SECURITY.md#audit-log) with the name of the server. See also [SECURITY.md](SECURITY.md#servers-and-plugins).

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
