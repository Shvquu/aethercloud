# Changelog

Changes that users notice, newest first. Versions follow [Semantic Versioning](https://semver.org).

## Unreleased

- Fixed: `aether group apply` and `aether proxy group apply` refused `first-line` and `second-line` in `motd`, and `messages` whose names have a hyphen, such as `server-started`.

## 1.2.0 (1 January 2027)

**When you upgrade:** maintenance of a group now makes players leave, see below. Upgrade the nodes, too, because most of the news needs the new node agent.

- **Backups of persistent servers**: by hand or on a schedule, while players are on the server, in the dashboard, with `aether backup`, the REST API and the SDK. A backup is checked before it is restored, the files it replaces are
  backed up first, and it stays when its server is deleted. Archives can lie on another disk or a network share, see [NODE.md](documentation/NODE.md#backups-of-persistent-servers). Upgrade the nodes, too.
- **Persistence can be switched** while a group has servers. Switched on, running servers keep the files they have. Switched off, their files are moved to `discarded` on the root before the next start, never deleted. Upgrade the node agents to use it.
- **Proxies: tab list, server list, maintenance and messages** are settings of the groups, in the dashboard, the command line and the API, and change without a restart. Texts above and below
  the player list, several texts for the server list and others during maintenance, and own messages, also for each server group, see [VELOCITY.md](documentation/VELOCITY.md#maintenance).
  **Changed**: when maintenance of a group begins, players without `aether.maintenance.bypass` have to leave: those on servers go to the fallback groups, those on proxies are disconnected.
  `kick-at-maintenance: false` lets them stay as before. Upgrade the nodes, too.
- **PlayerAPI, ServerAPI and GroupAPI** for plugins on Paper and Velocity and for modules: control players, servers and groups of the whole network, with every setting, see
  [BRIDGE.md](documentation/BRIDGE.md#playerapi-serverapi-and-groupapi). `plugin-permissions` of a group says what its plugins may do; by default they can only read. The API of 1.0.0 stays as it is.
- **Messages to players** in the chat, above the hotbar and as title, sending players to the best server of a group, and changing single settings of a group with `PATCH`, in the REST API and the SDK. Upgrade the nodes, too.
- **Notifications**: players with the permission `aether.notify` see in the chat when a server starts or stops. The texts can be changed, see [VELOCITY.md](documentation/VELOCITY.md#notifications).
- **The dashboard from everywhere**: `sudo aether tunnel start` makes it reachable through a Cloudflare Tunnel, with HTTPS and without an open port. Without an account it gets a random address, with `--hostname` one of your own domain at
  Cloudflare. See [INSTALLATION.md](documentation/INSTALLATION.md#cloudflare-tunnel).
- **Consoles with screen**: `sudo aether-node screen Lobby-1` on a root server opens the console of a server in GNU Screen, to read along and to type commands. Leaving it with Ctrl-A, D does not touch the server, see
  [NODE.md](documentation/NODE.md#consoles-with-screen). Servers have a session from their next start with the new agent.
- Fixed: while a node agent restarted, its proxies forgot the servers of the network for a moment, and players could not join.

## 1.1.0 (31 December 2026)

- **One command** installs everything on Debian or Ubuntu: `curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash`. It works with release 1.0.0, too.
- **Updates with one command**: `sudo aether update` on the controller and `sudo aether-node update` on root servers download the newest release, check it and install it. Release 1.0.0 needs `upgrade.sh` of the new release once more.

## 1.0.0 (31 December 2026)

The first version.

- **Controller** with REST API, WebSocket events, roles and tokens, audit log, metrics, alerts, diagnostics and Prometheus output. Several controllers can run for failover.
- **Node agent** for any number of root servers. Servers keep running while it restarts.
- **Server and proxy groups** with automatic scaling, placement rules, recovery after crashes and lost roots, persistent servers, and maintenance.
- **Templates** with versions, inheritance, placeholders and rolling updates with automatic return.
- **AETHER-Bridge** for Paper, Purpur and Folia, Minecraft 1.21 to 1.21.11 and 26.1 to 26.3, with an API for plugins.
- **AETHER-Proxy** for Velocity 3.4 and 4.4: routing, fallback, several proxies on several roots, and transfer of players when a proxy stops.
- **Dashboard**, **command line** and **Java SDK**.
- **Cloudflare module** for DNS and Spectrum, with a dry run and protection for records of others.
- **Modules**: an interface for extensions of the controller.
- **Libraries** for plugins, modules and programs in a public Maven repository, for Gradle and Maven without a token.
- **One ZIP archive** per release with controller, node agent and command line, next to the single archives.
- **License**: MIT.
- **Installers** for Debian and Ubuntu with upgrades that undo themselves on failure, backups and restore, and container images.
