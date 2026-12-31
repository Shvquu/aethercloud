# Configuration

Files configure the programs; everything about the network itself (roots, groups, templates, accounts) is stored in the database and
changed in the dashboard, with the [command line](CLI.md) or through the [API](API.md).

| | |
| --- | --- |
| [Controller](#controller) | `/etc/aether/controller.yml` |
| [Node agent](#node-agent) | `/etc/aether/node.yml` |
| [Network](#network) | `aether settings` |
| [Roots](#roots) | `aether root register`, dashboard |
| [Groups](#groups) | YAML files with `aether group apply`, dashboard |
| [Templates](#templates) | `aether template upload`, dashboard |
| [Plugins](#plugins) | files in templates |

## Files and environment variables

Both programs read a YAML file. A key that does not exist, or a value that makes no sense, stops the start with a message that names it.
Changes take effect after a restart; servers and proxies keep running while the node agent restarts.

Values can come from elsewhere:

| | |
| --- | --- |
| `${env:NAME}` | An environment variable |
| `${env:NAME:default}` | The same with a default |
| `${file:/path}` | The content of a file, without spaces and line breaks at its ends |

Every setting can also be an environment variable: the prefix `AETHER_CONTROLLER_` or `AETHER_NODE_`, then the name in capitals with `_` for
`-`, and `__` between levels. A list is written as `[a, b]`. The environment wins over the file, and the file may be missing.

```sh
AETHER_CONTROLLER_DATABASE__POOL_SIZE=32
AETHER_CONTROLLER_SECURITY__TRUSTED_PROXIES='[10.0.0.5]'
AETHER_NODE_SOFTWARE__CONTACT=https://example.com
```

The services read `/etc/aether/controller.env` and `/etc/aether/node.env`. These variables are not settings of the files:

| Variable | Program | |
| --- | --- | --- |
| `AETHER_CONFIG_FILE` | Controller | Path of the configuration, by default `/etc/aether/controller.yml` |
| `AETHER_ADMIN_PASSWORD` | Controller | Password of the account `admin`, used only when there is no account yet. Without it the controller generates one and writes it to `initial-admin-password` in its data directory |
| `AETHER_CONTROLLER_OPTS` | Controller | Options for Java, such as `-Xmx2g` |
| `AETHER_NODE_OPTS` | Node | The same for the agent. Memory of servers is set in their group |
| `AETHER_ENROLL_CONTROLLER`, `AETHER_ENROLL_TOKEN` | Node container | Join the cloud at the first start |
| `AETHER_URL`, `AETHER_TOKEN` | Command line | See [CLI.md](CLI.md#sign-in) |

## Controller

[`deployment/examples/controller.yml`](../deployment/examples/controller.yml) contains every setting with its default. Only
`database.password` is required.

| Setting | Default | |
| --- | --- | --- |
| `id` | host name | Name of this controller in logs and on the system page |
| `data-directory` | `/var/lib/aether-controller` | Master key, TLS identity and template archives. Several controllers share it, see [CONTROLLER.md](CONTROLLER.md#several-controllers) |
| `dashboard` | `/opt/aether/dashboard` | Files of the dashboard. If the directory does not exist, there is only the API |
| `modules-directory` | `/opt/aether/modules` | Jars of [modules](DEVELOPMENT.md#modules) |
| `http.bind` | `127.0.0.1` | Address for dashboard and API. Use another one only with HTTPS |
| `http.port` | `7400` | |
| `http.certificate`, `http.key` | none | PEM files; together they turn on HTTPS |
| `nodes.bind` | `0.0.0.0` | Address for node agents. This connection is always encrypted |
| `nodes.port` | `7420` | |
| `nodes.advertise` | host name and port | Address that enrollment commands contain |
| `nodes.keystore-password` | none | Password of the key store that holds the TLS identity |
| `database.url` | `jdbc:postgresql://localhost:5432/aether` | Add `?sslmode=verify-full` for a database on another machine |
| `database.username` | `aether` | |
| `database.password` | required | |
| `database.pool-size` | `16` | Connections; at least 2 |
| `redis.url` | none | `redis://` or `rediss://`. Passes events on to standby controllers and [other programs](API.md#events) |
| `cluster.degraded-after-seconds` | `15` | A node that is silent for so long gets nothing new. At least 10, because nodes report every 5 seconds |
| `cluster.unreachable-after-seconds` | `30` | From here on the node counts as failed, and the recovery policies of the groups apply |
| `cluster.drain-timeout-seconds` | `600` | A draining root loses its servers after this time even if there are players |
| `cluster.enrollment-token-hours` | `24` | How long an enrollment command is valid |
| `cluster.retention.raw-metrics-hours` | `6` | Metrics in full detail |
| `cluster.retention.metrics-days` | `90` | Metrics as averages per minute |
| `cluster.retention.audit-days` | `365` | Audit log |
| `cluster.retention.crash-days` | `90` | Crash reports |
| `cluster.retention.player-days` | `90` | Player sessions, including addresses of players |
| `security.session-hours` | `12` | A session ends after this time without a request |
| `security.session-max-days` | `14` | A session ends after this time in any case |
| `security.requests-per-minute` | `600` | Per account, or per address before sign-in |
| `security.logins-per-minute` | `10` | Per address and per account name |
| `security.trusted-proxies` | `[]` | Addresses or networks of web servers in front of the controller. Only their `X-Forwarded-For` is believed |
| `security.secure-cookies` | `true` | `false` only for plain HTTP in a trusted network |

## Node agent

| Setting | Default | |
| --- | --- | --- |
| `controllers` | address of the enrollment | `[host:port, …]` of every controller |
| `data-directory` | `/var/lib/aether-node` | Identity of the node, files of servers, downloaded software and templates |
| `plugins-directory` | `/opt/aether/plugins` | `aether-bridge.jar` and `aether-proxy.jar`, which the agent puts into servers and proxies |
| `templates-directory` | `templates` in the data directory | [Templates](#templates) with the storage `NODE_LOCAL` |
| `java-homes` | `[]` | Java installations outside of `/usr/lib/jvm` and `/opt/java`. The agent picks the oldest one that a Minecraft version supports |
| `stop-servers-on-shutdown` | `false` | `true` stops servers together with the agent. Containers need it. On a normal machine, servers keep running while the agent restarts, and are stopped properly when the machine shuts down |
| `console-max-mb` | `32` | A larger console file is replaced by a new one |
| `backups-directory` | `backups` in the data directory | [Backups of persistent servers](NODE.md#backups-of-persistent-servers). A directory you name has to exist, and the service [needs access to it](NODE.md#keep-backups-on-another-machine) |
| `backup-min-free-mb` | `2048` | A backup or restore is given up before less space than this is left |
| `software.paper-api` | `https://fill.papermc.io/v3` | Downloads of Paper and Velocity |
| `software.purpur-api` | `https://api.purpurmc.org/v2` | Downloads of Purpur |
| `software.contact` | none | Your web address or e-mail. PaperMC asks programs that download from it to send one |
| `software.allow-experimental` | `false` | Also use builds that are not marked as stable, for a new Minecraft version |
| `software.local-directory` | none | Directory with your own jars, named like `paper-1.21.11.jar` or `velocity-3.4.0.jar`. They win over downloads |

## Network

`aether settings`, or Settings in the dashboard.

| Setting | Default | |
| --- | --- | --- |
| `name` | `AETHER` | Name of the network, also `${aether.network}` in templates |
| `eulaAccepted` | `false` | You accept the [Minecraft EULA](https://aka.ms/MinecraftEULA). Paper and Purpur servers do not start without it |
| `statsIntervalSeconds` | `5` | Time between usage reports of nodes |

## Roots

| Setting | Default | |
| --- | --- | --- |
| `publicAddress` | none | Address players use for proxies on this root |
| `privateAddress` | none | Address other roots use to reach its servers. Never shown to players |
| `network` | none | Roots with the same value reach each other by private address. Others use the public one |
| `region`, `latitude`, `longitude` | none | For placement and for choosing a near proxy |
| `tags`, `groups` | `[]` | For placement |
| `priority` | `0` | Higher values are preferred |
| `limits.reservedMemoryMb` | `1024` | Memory that stays free for the system |
| `limits.memoryOvercommit` | `1.0` | Above 1, servers may reserve more memory than the machine has |
| `limits.cpuOvercommit` | `4.0` | Servers may reserve so many times the cores of the machine |
| `limits.maxInstances` | `200` | |
| `limits.portStart`, `limits.portEnd` | `30000`, `30999` | Ports for servers and proxies |

## Groups

A group describes servers or proxies that are the same. `aether group export Lobby` prints one, `aether group apply lobby.yml` creates or
replaces one. The API uses the same names in camel case, such as `minServers`. Examples:
[lobby.yml](../deployment/examples/lobby.yml), [eu-proxy.yml](../deployment/examples/eu-proxy.yml).

| Setting | Default | |
| --- | --- | --- |
| `name` | required | 1 to 32 letters, digits, `-` or `_`. Servers are called `<name>-<number>` |
| `type` | `PAPER` | `PAPER`, `PURPUR`, `VELOCITY`, or `CUSTOM`: a server jar of your own, see [below](#custom-servers) |
| `minecraft-version` | required | Such as `1.21.11` or `26.3`. For proxies the version of Velocity, or `latest`, which is the default |
| `build` | newest stable | A fixed build of the software |
| `description` | none | |
| `min-servers` | `0` | Always running |
| `max-servers` | `min-servers`, at least 1 | Upper limit, at most 1000 |
| `memory.min`, `memory.max` | `1024`, `2048` | Heap in MiB. Proxies: 512 and 512 |
| `resources.cpu-limit` | `2` | Cores that Java may use. Proxies: 1 |
| `resources.ram-limit` | heap and an eighth, at least 256 more | MiB that are reserved on the root |
| `resources.disk-mb` | `1024` | MiB that are reserved on the root |
| `scaling.enabled` | `false` | Start and stop servers by demand |
| `scaling.min-players` | `0` | With fewer players in the group, only `min-servers` stay |
| `scaling.max-players` | `100` | Players per server |
| `scaling.scale-up-threshold` | `80` | Percent of all places in use at which a server is added |
| `scaling.scale-down-threshold` | `20` | Percent below which an empty server is removed |
| `scaling.cpu-threshold` | `0` | Average CPU usage in percent that also adds a server; 0 turns this off |
| `scaling.cooldown-seconds` | `60` | Pause between two changes |
| `scaling.manual-count` | none | Exactly so many servers; `aether group scale` sets it |
| `placement.roots`, `placement.exclude-roots` | `[]` | Only these roots, never these roots |
| `placement.root-groups` | `[]` | Roots in one of these root groups |
| `placement.regions` | `[]` | Roots in one of these regions |
| `placement.tags` | `[]` | Roots with all of these tags |
| `placement.spread` | `true` | Prefer roots with fewer servers of this group. Proxies always go to the root with the fewest proxies of their group that has room, before its load and priority count |
| `recovery.on-root-failure` | `REPROVISION` | Replace servers of a failed root on others, or `WAIT` for it. `WAIT` is the default of persistent groups |
| `recovery.root-failure-delay-seconds` | `30` | Time before that, after the root counts as failed |
| `recovery.restart-on-crash` | `true` | |
| `recovery.max-crashes` | `3` | With more crashes in the time below, a server stays off and an alert is raised |
| `recovery.crash-window-seconds` | `600` | |
| `routing.strategy` | `lowest-players` | How proxies choose a server: `lowest-players`, `least-loaded`, `round-robin`, `priority`. For proxy groups see [VELOCITY.md](VELOCITY.md#several-proxies) |
| `routing.initial` | `false` | Joining players come here |
| `routing.priority` | `0` | Higher values come first among initial groups |
| `routing.fallback-groups` | `[]` | Where players go when their server stops. Empty: the initial groups |
| `templates` | `[]` | Names; files of later ones win |
| `auto-start` | `true` | `false`: `min-servers` are created but not started |
| `persistent` | `false` | Servers keep their files and stay on their root. Scaling is not possible then. [Can be changed](NODE.md#persistent-servers) while servers exist |
| `backup.interval-hours` | `0` | Hours between automatic [backups](NODE.md#backups-of-persistent-servers) of persistent servers, at most 744; 0 for none |
| `backup.time` | `04:00` | Time of day from which the hours are counted, in the time zone of the controller |
| `backup.keep` | `7` | Backups of each server to keep, besides those made by hand |
| `backup.exclude` | `cache/**`, `libraries/**`, `versions/**`, `logs/**` | Files that are left out of backups, as patterns from the directory of the server |
| `maintenance` | `false` | Only players with `aether.maintenance.bypass` may join. `aether group maintenance` and `aether proxy group maintenance` switch it |
| `kick-at-maintenance` | `true` | When maintenance begins, players of a server group are moved to its fallback groups, and those of a proxy group are disconnected. `false`: they can stay |
| `messages` | `{}` | Texts for players, see [VELOCITY.md](VELOCITY.md#messages) |
| `plugin-permissions` | `[players.read, instances.read]` | What plugins on these servers may do through [PlayerAPI, ServerAPI and GroupAPI](BRIDGE.md#permissions-of-plugins) |
| `proxy.tablist.pages` | `[]` | Only for proxy groups: texts above and below the list of players, see [VELOCITY.md](VELOCITY.md#tab-list) |
| `proxy.tablist.interval-seconds` | `5` | How often its numbers are renewed and the next page is shown |
| `proxy.motd`, `proxy.maintenance-motd` | `[]` | Only for proxy groups: texts for the [server list](VELOCITY.md#server-list) |
| `priority` | `0` | When there is not enough room, groups with higher values come first |
| `ports.start`, `ports.end` | range of the root | |
| `jvm-args` | `[]` | More options for Java, beginning with `-X` or `-D`. Options that run other programs are refused |
| `properties` | `{}` | Entries for `server.properties`, or `velocity.toml` for proxies (`advanced.compression-level: "6"`) |
| `variables` | `{}` | Placeholders for templates, and `forced-host.<host>` for proxies, see [VELOCITY.md](VELOCITY.md#hosts) |
| `startup-timeout-seconds` | `180` | A server that is not ready then counts as crashed |
| `stop-timeout-seconds` | `45` | After this time the process is ended |

AETHER itself sets the port, the address, player forwarding and, unless `properties` contains them, the number of players. With
`online-mode: "true"` in `properties`, players join a server directly and without a proxy.

### Custom servers

The type `CUSTOM` runs the file `server.jar` from a template. AETHER does not change the files of such a server and does not install
AETHER-Bridge. Its template therefore sets the port to `${aether.port}`, contains `aether-bridge.jar` if the server can run Paper plugins,
and turns on Velocity's modern player forwarding with the secret `${aether.forwarding-secret}`, a placeholder that only these servers have.

## Templates

A template is a set of files for servers and proxies: plugins, worlds, configurations. Each upload is a new version.

| Setting | Default | |
| --- | --- | --- |
| `scope` | `GROUP` | `GLOBAL`: for every server and proxy. `GROUP`: for groups that name it. `SERVER`: for the one server with the same name |
| `storage` | `CENTRAL` | `CENTRAL`: the controller keeps the archive and sends it to nodes. `NODE_LOCAL`: a directory of this name in `templates-directory` on each node, which you maintain. `HTTP`: a zip archive on an HTTPS server, fixed by its SHA-256 |
| `parent` | none | Another template whose files come first |
| `exclusions` | `[]` | Files that are left out, such as `logs/**` or `**/*.bak` |
| `variables` | `{}` | Values for placeholders |

Files are put together in this order, and later ones replace earlier ones: global templates by name, the templates of the group in their
order and each after its parent, then the template of the server.

**Placeholders** `${name}` are replaced in `yml`, `yaml`, `properties`, `toml`, `json`, `conf`, `cfg`, `ini` and `txt` files up to 1 MiB.
Unknown ones stay as they are. Variables of the group win over those of templates. These always exist:

| | |
| --- | --- |
| `${aether.name}`, `${aether.id}`, `${aether.group}` | The server or proxy |
| `${aether.node}`, `${aether.port}` | Where it runs |
| `${aether.version}` | Its Minecraft or Velocity version |
| `${aether.max-players}` | Its places |
| `${aether.network}` | Name of the network |

A server that is not persistent gets fresh files at every start. A persistent one gets them when it is created and again when a template
has changed; files that are replaced then are kept in `.aether/backups` in its directory, for the last five changes.

`aether template deploy` restarts running servers one after the other so that they use the new version, and returns to the old one if one
fails to start. Placeholders are no secret store: whoever may read templates or files of a server sees them.

## Plugins

Both plugins work without configuration. To change texts, put the file into a template:

| Plugin | File | |
| --- | --- | --- |
| AETHER-Bridge | `plugins/AETHER-Bridge/config.yml` | [Settings](BRIDGE.md#settings) |
| AETHER-Proxy | `plugins/aether-proxy/aether-proxy.properties` | [Settings](VELOCITY.md#settings) |

Settings of the Cloudflare module are described in [CLOUDFLARE.md](CLOUDFLARE.md).
