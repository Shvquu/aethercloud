# Velocity and AETHER-Proxy

AETHER runs Velocity proxies in proxy groups, as it runs servers in server groups. The node agent installs the plugin AETHER-Proxy into each
proxy. The plugin knows all servers of the network, registers and removes them as they start and stop, and decides where players go.
`velocity.toml` needs no servers.

It uses only the public API of Velocity. Each release is checked against Velocity 3.4 and 4.4.

- [Where players go](#where-players-go)
- [Hosts](#hosts)
- [Several proxies](#several-proxies)
- [When a proxy stops](#when-a-proxy-stops)
- [Maintenance](#maintenance)
- [Server list](#server-list)
- [Tab list](#tab-list)
- [Messages](#messages)
- [Player forwarding](#player-forwarding)
- [Commands and permissions](#commands-and-permissions)
- [Notifications](#notifications)
- [Settings](#settings)
- [API for plugins](#api-for-plugins)

## Where players go

**Joining players** go to a server of the groups with `routing.initial: true`, those with a higher `routing.priority` first.

**When a server stops or crashes**, its players move to its `routing.fallback-groups` in order, then to the initial groups. A player is
disconnected only if there is no server at all.

**When a server kicks a player**, for example from a game, the player moves to the fallback groups as well and sees the reason. A kick from
an initial group removes the player from the network, because there is no place left to return to.

Within a group, `routing.strategy` decides. Full servers, and servers in maintenance or about to be removed, are left out:

| Strategy | Chooses |
| --- | --- |
| `lowest-players` | The server with the fewest players |
| `least-loaded` | The server with the least processor load |
| `round-robin` | One after the other |
| `priority` | The first server by name until it is full, then the next. Keeps players together |

A plugin can [add strategies](#api-for-plugins).

## Hosts

A variable of the proxy group sends players who entered a certain address to a group or server:

```yaml
name: Proxy
type: VELOCITY
variables:
  forced-host.bedwars.example.com: BedWars
  forced-host.build.example.com: Build-1
```

If nothing runs there, players join the initial groups. The change is effective at once.

## Several proxies

Any number of proxies can run on any number of roots. They are equal: each knows all servers, none depends on another, and the number of
players in the server list is that of the whole network.

```yaml
name: Proxy
type: VELOCITY
min-servers: 3
max-servers: 5
ports: { start: 25565, end: 25565 }      # one proxy per root, always on the standard port
placement:
  root-groups: [edge]
```

What is needed besides is a way for players to reach one of them:

| | |
| --- | --- |
| DNS with several addresses | The [Cloudflare module](CLOUDFLARE.md) publishes the proxies that can take players, and withdraws the others. With `SRV` records, proxies may use any port |
| Load balancer for TCP | Ask `GET /proxy-groups/{name}/endpoints` for the current list, best first |
| Your own launcher or lobby | The same |

`aether proxy group endpoints Proxy` shows that list. For a proxy group, `routing.strategy` sets its order:

| Strategy | Best proxy |
| --- | --- |
| `lowest-players` | Fewest players in relation to its places |
| `least-connections` | Fewest players |
| `health` | Least load of processor, memory and places |
| `priority` | Highest priority of its root |
| `geographic` | Nearest to `latitude` and `longitude`, or in the same `region`, of the request |
| `round-robin` | One after the other |

If a proxy group has no proxy that can take players, the list contains those of its `routing.fallback-groups`.

## When a proxy stops

Minecraft connects a player to one proxy, and no DNS record can move a player who is already connected. So before AETHER stops a proxy, for a
restart, an update or because fewer are needed, the plugin asks each player's game to connect to another proxy of the group, which takes the
game a second or two. That needs Minecraft 1.20.5 or newer in the player's game, and a public address of the other proxy's root. Other
players are disconnected with `message.restart`. When a proxy or its root *fails*, its players lose the connection and join again through
one of the others.

## Maintenance

| | Command | Who cannot join | Players who are there |
| --- | --- | --- | --- |
| The network | `aether proxy group maintenance Proxy on` | Everyone, on the proxies of this group | are disconnected |
| A server group | `aether group maintenance BedWars on` | Everyone, on the servers of this group | are moved to the fallback groups of the group, then the initial groups. Without a free place there, they are disconnected |
| One server | In the dashboard, or `PATCH /servers/{id}` of the [API](API.md) | Everyone, on this server | stay |

`off` ends it. The dashboard and the API can do the same. With `kick-at-maintenance: false` in the group, players who are there can stay. Players with
`aether.maintenance.bypass` can always join and stay. Each case has its own [message](#messages).

If there are several proxy groups, each has its own maintenance.

## Server list

`proxy.motd` of the proxy group is what players see before they join, and `proxy.maintenance-motd` takes its place during maintenance of the proxy
group. With several entries, one is chosen each time. A change is effective at once, without a restart.

```yaml
name: Proxy
type: VELOCITY
proxy:
  motd:
    - first-line: "<gradient:aqua:blue><bold>My network</bold></gradient>"
      second-line: "<gray>Minecraft 1.21 to 26.3"
      hover: ["<yellow>play.example.com", "<gray>We are happy to see you"]
  maintenance-motd:
    - first-line: "<red>We are in maintenance"
      second-line: "<gray>Back at eight"
      version: "<red>Maintenance"
```

| | |
| --- | --- |
| `first-line`, `second-line` | The two lines, as [MiniMessage](https://docs.papermc.io/adventure/minimessage/format/). `<online>`, `<max>` and `<proxy>` are replaced |
| `hover` | Lines that appear when the mouse is over the number of players |
| `version` | A text in place of the number of players. The game shows it with a crossed out connection, but players can join as usual |

Without `motd`, `motd` in `properties` of the group or a template decides, as in any Velocity proxy. Without `maintenance-motd`, the text
`ping.maintenance` of the [settings](#settings) is shown.

## Tab list

Texts above and below the list of players:

```yaml
proxy:
  tablist:
    interval-seconds: 5
    pages:
      - header: "<aqua><bold>My network</bold><newline><gray>You are on <white><server>"
        footer: "<gray><online> of <max> players online, <ping> ms"
      - header: "<aqua><bold>My network</bold><newline><gray>You are on <white><server>"
        footer: "<gray>discord.example.com"
```

`<player>`, `<server>`, `<group>`, `<proxy>`, `<online>`, `<max>` and `<ping>` are replaced. The numbers are renewed every `interval-seconds`, 5 by
default. With several pages, the next one is shown then, on all proxies at the same time. Without pages, the tab list is left to the servers. If a plugin on
a server sets it as well, the two replace each other in turn, so use only one of them.

## Messages

`messages` of a group replaces texts that players get. They are [MiniMessage](https://docs.papermc.io/adventure/minimessage/format/), and changes are
effective at once.

```yaml
name: BedWars
minecraft-version: 1.21.11
messages:
  maintenance: "<yellow>We are building new maps. Have fun in the lobby!"
  moved: "<gray><from> has ended. You are on <server> now."
  kicked: "<red>You left <server>:</red> <reason>"
```

| Name | When | Replaced | In a server group |
| --- | --- | --- | --- |
| `maintenance` | In a proxy group: the network is in maintenance. In a server group: this group is | `<server>` in a server group | yes |
| `server-maintenance` | A server or its group is in maintenance, and the group has no `maintenance` message | `<server>` | |
| `moved` | A server stopped or crashed, and the player is on another one | `<server>` the new one, `<from>` the previous one | yes |
| `kicked` | A server kicked the player, who is on another one now | `<server>` the previous one, `<target>` the new one, `<reason>` | yes |
| `no-server` | There is no server for the player | | |
| `unavailable` | The server or group that the player asked for cannot be reached | `<server>` | |
| `already-there` | `/hub` in the lobby | | |
| `restart` | The proxy stops and cannot hand the player over | | |
| `server-started` | A server is running, for players with [`aether.notify`](#notifications) | `<server>` | |
| `server-stopped` | A server is not running any more, for the same players | `<server>` | |

The text of the server group comes first, then the one of the proxy group, then `message.<name>` of the [settings](#settings).

## Player forwarding

Velocity's modern forwarding is turned on for all proxies and servers, with a secret that AETHER generated for your network. Servers thus
know the real address and identity of players, and refuse connections that do not come from your proxies. The secret is in the files of
every server and proxy, so whoever may read those can see it, see [SECURITY.md](SECURITY.md#servers-and-plugins).

## Commands and permissions

| Command | | Permission |
| --- | --- | --- |
| `/hub`, `/lobby` | Go to the best server of the initial groups | none |
| `/cloud` | Shows this proxy and all servers | `aether.command` |

`aether.maintenance.bypass` lets a player join what is in maintenance. Permissions come from a permissions plugin on the proxy, such as
LuckPerms.

## Notifications

Players with the permission `aether.notify` get a message in the chat, wherever they are in the network, when a server

- **starts**: it is running and players can join it, or
- **stops**: on purpose, because it is no longer needed, after a crash, or because its root failed.

A restart shows as both. What already runs when a proxy starts is not announced, and proxies are not announced at all.

With LuckPerms on the proxy, `/lpv group team permission set aether.notify true` gives it to the group `team`.

`server-started` and `server-stopped` in the [messages](#messages) of the proxy group replace the texts. An empty one turns that message off:

```yaml
name: Proxy
type: VELOCITY
messages:
  server-started: "<gray>[<green>+</green>] <server>"
  server-stopped: ""
```

## Settings

Texts are best set in the [group](#messages), where they take effect at once. What is below them and the other settings are in
`plugins/aether-proxy/aether-proxy.properties`, read at the start. Put it into a template to change it for a group.

| Setting | Default | |
| --- | --- | --- |
| `hub.commands` | `hub, lobby` | Empty turns the commands off |
| `ping.network-players` | `true` | Show the players of the whole network in the server list instead of those of this proxy |
| `ping.maintenance` | a text | Server list during maintenance of the proxy group without `maintenance-motd`. Empty keeps the normal one |
| `message.maintenance`, `message.server-maintenance`, `message.no-server`, `message.moved`, `message.kicked`, `message.already-there`, `message.unavailable`, `message.restart`, `message.server-started`, `message.server-stopped` | texts | Used where no group has such a [message](#messages) |

Other settings of `velocity.toml` go into `properties` of the group, such as `advanced.compression-level`, or into a template. AETHER sets
`bind` and player forwarding itself.

## API for plugins

`compileOnly("cloud.aether:aether-proxy-api:VERSION")`, from [AETHER's repository](LIBRARIES.md) for Gradle and Maven, and
`@Plugin(dependencies = @Dependency(id = "aether-proxy"))`.

```java
AetherProxyAPI aether = AetherProxyAPI.getInstance();
aether.getServers("BedWars");
aether.connectToGroup(player.getUniqueId(), "BedWars").thenAccept(arrived -> …);

// Groups with routing.strategy "party" now keep members of a party together.
aether.registerStrategy("party", (candidates, request) -> candidates.stream()
    .sorted(Comparator.comparing(server -> !server.name().equals(parties.serverOf(request.player()))))
    .toList());
```

The strategy must be registered on every proxy. A group whose strategy a proxy does not know uses `lowest-players` there.

`getPlayerAPI()`, `getServerAPI()` and `getGroupAPI()` control the whole network, see [BRIDGE.md](BRIDGE.md#playerapi-serverapi-and-groupapi). What plugins on the
proxies may do is `plugin-permissions` of the proxy group.
