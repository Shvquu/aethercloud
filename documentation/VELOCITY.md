# Velocity and AETHER-Proxy

AETHER runs Velocity proxies in proxy groups, as it runs servers in server groups. The node agent installs the plugin AETHER-Proxy into each
proxy. The plugin knows all servers of the network, registers and removes them as they start and stop, and decides where players go.
`velocity.toml` needs no servers.

It uses only the public API of Velocity. Each release is checked against Velocity 3.4 and 4.4.

- [Where players go](#where-players-go)
- [Hosts](#hosts)
- [Several proxies](#several-proxies)
- [When a proxy stops](#when-a-proxy-stops)
- [Player forwarding](#player-forwarding)
- [Commands and permissions](#commands-and-permissions)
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

## Settings

`plugins/aether-proxy/aether-proxy.properties`, read at the start. Put it into a template to change it for a group.

| Setting | Default | |
| --- | --- | --- |
| `hub.commands` | `hub, lobby` | Empty turns the commands off |
| `ping.network-players` | `true` | Show the players of the whole network in the server list instead of those of this proxy |
| `ping.maintenance` | a text | Server list during maintenance of the proxy group. Empty keeps the normal one |
| `message.maintenance`, `message.server-maintenance`, `message.no-server`, `message.moved`, `message.kicked`, `message.already-there`, `message.unavailable`, `message.restart` | texts | [MiniMessage](https://docs.papermc.io/adventure/minimessage/format/), with `<server>` and `<reason>` where they make sense |

Other settings of `velocity.toml` go into `properties` of the group, such as `motd` or `advanced.compression-level`, or into a template. AETHER sets
`bind` and player forwarding itself.

## API for plugins

`compileOnly("cloud.aether:aether-proxy-api:VERSION")`, from the [same repository](BRIDGE.md#api-for-plugins) as the bridge API, and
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
