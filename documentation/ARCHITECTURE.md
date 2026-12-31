# Architecture

```mermaid
flowchart TB
    people([Dashboard, CLI, SDK, your programs]) -->|HTTPS: REST and WebSocket| controller
    players([Players]) -->|Minecraft| proxy
    subgraph control[Control]
        controller[Controller, leading] --- database[(PostgreSQL)]
        standby[Controller, standby] -.- database
        controller -.->|events| redis[(Redis, optional)]
    end
    subgraph edge[Root server with proxies]
        agent1[Node agent] --- proxy[Velocity + AETHER-Proxy]
    end
    subgraph games[Root server with servers]
        agent2[Node agent] --- server[Paper + AETHER-Bridge]
    end
    agent1 -->|TLS 1.3| controller
    agent2 -->|TLS 1.3| controller
    proxy -->|Minecraft, modern forwarding| server
```

| Term | |
| --- | --- |
| **Root** | A machine that runs Minecraft servers or proxies. It has exactly one **node agent** |
| **Instance** | A server or a proxy: one Java process on one root |
| **Group** | The definition of instances that are alike |
| **Template** | Files for instances, with versions |

Three ideas shape everything else:

1. **Say what, not how.** Users change what the network should look like. The controller compares that with what is there, again and again, and
   does what is missing. A lost message or a restart at the wrong moment is therefore only a delay.
2. **Players do not depend on the control plane.** Proxies route with their own copy of the network. The controller, an agent or the database can
   be away without anyone being disconnected.
3. **There is one truth.** It is in PostgreSQL. Everything in memory can be rebuilt from it and from reports of the nodes.

The reasons for the larger decisions are in the [decision records](adr/README.md).

## Parts of the source

| Directory | |
| --- | --- |
| `common` | Errors, configuration, cryptography, Minecraft versions |
| `api/api-models` | Objects of the REST API, shared by the controller, SDK and command line |
| `protocol` | Messages between controller, node and plugins, and the connection that carries them |
| `controller/controller-database` | Tables, migrations, repositories, leader election |
| `controller/controller-security` | Accounts, sessions, tokens, permissions, limits |
| `controller/controller-network` | Endpoint for node agents |
| `controller/controller-core` | The logic: scheduling, reconciling, scaling, templates, players, monitoring |
| `controller/controller-api` | Spring Boot application: REST, WebSocket, dashboard files, modules |
| `node/node-process` | Java processes and consoles |
| `node/node-deployment` | Software, templates, files and configuration of instances |
| `node/node-monitoring` | Usage of machine and processes |
| `node/node-agent` | Puts the parts together and talks to the controller and plugins |
| `link/link-client` | The plugins' side of the connection to the agent |
| `bridge`, `proxy` | Plugins for Paper and Velocity, each with a public API |
| `modules/module-api`, `modules/cloudflare` | Interface for extensions of the controller, and the Cloudflare module |
| `sdk`, `cli`, `dashboard` | Clients of the REST API |
| `deployment` | Installers, services, containers, examples |
| `tests/e2e`, `tests/install` | Whole networks in one test, and installations on fresh machines |

`controller-core` does not know HTTP or Spring, and nothing in `node` or the plugins knows the controller's classes; they share only `protocol`.

## Controller

**The reconciler** runs every second and whenever something has changed. For each group it creates or removes instances until the number
is right, places waiting instances on roots, and gives nodes their orders. Each instance has a *desired* state, which users and rules set, and an *actual* one,
which only reports of its node change:

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> PREPARING: placed on a root
    PREPARING --> STARTING: files are ready
    STARTING --> RUNNING: plugin reports ready
    RUNNING --> STOPPING
    STOPPING --> STOPPED
    STOPPED --> PENDING: start
    PREPARING --> CRASHED
    STARTING --> CRASHED
    RUNNING --> CRASHED
    CRASHED --> PENDING: after a pause
    RUNNING --> LOST: root unreachable
    LOST --> RUNNING: root is back
```

**The scheduler** first removes roots that cannot take the instance (state, placement rules, memory, processor, disk, number of instances) and then scores the
others by free memory, load, priority, spread within the group, and preferences of modules. For proxies the spread
comes first, so that one failed root does not take all of them. If none is left, the instance waits, and says why for every root.
The scheduler has no side effects, so the same situation always has the same result.

**Scaling** compares players of a group with its places. It adds one instance when the threshold is passed, removes an empty one below the lower threshold, and
waits for the cooldown in between.

**No two decisions compete**, because only the leading controller places instances, one after the other, and saves root and port of an instance before its node hears of it.
Changes to one instance are made one after the other under a lock, each based on what the database contains at that moment.

**Events** come from one place in the core after a change was saved, and go to WebSocket clients, modules, and Redis if it is configured. Each has the permission that is needed
to see it.

**Several controllers**: one leads, chosen by a lock in PostgreSQL. Each leadership has a number, the epoch, which increases. Nodes remember the highest
epoch and refuse orders with a lower one. A leader that loses its database connection ends its process.

## Node

The agent keeps a record of each process on disk, so after a restart it finds its instances again by process id and start time, and connects to them.

**Start of an instance**: get the software and check its hash; put templates together in an empty directory; replace placeholders; write
what AETHER itself decides (port, forwarding); add the plugin; start Java with a fixed list of arguments; wait until the plugin says that the server accepts players.

**Stop**: tell the plugin, which moves or informs the players; send `stop` to the console; after the time limit end the process.

**Usage** of the machine and every process is measured every few seconds, and sent together with players and TPS from the plugins.

## Connections

**Controller and node** speak a protocol of length-prefixed JSON messages over TLS 1.3. The node opens the connection, checks the fingerprint of
the controller's key, and signs a random value to prove who it is. Then it sends a snapshot of all it runs, so both sides start with the same picture.

- *Requests* have an answer and a time limit.
- *Reports* that must not be lost, such as a crash or a player who joined, wait in an outbox until the other side has confirmed them, and are recognized when they arrive twice.
- *The list of servers* for proxies is sent as differences with a revision number; a gap leads to a new full list.
- Both sides name the range of protocol versions they know and use the highest they share. Unknown fields are ignored, so agents and controllers of neighbouring versions work together.

**Node and plugin** use the same protocol without TLS over the loopback address. The plugin proves with a random token, from a file only the server's user can read, which
instance it is.

**Clients** use the [REST API and a WebSocket](API.md).

## Storage

PostgreSQL holds everything that has to survive: roots, groups, instances, templates (their archives are files), accounts, audit log, metrics and documents
of modules. Tables are created and changed by numbered migrations when the controller starts. Metrics are kept in detail for hours and as averages per minute for
months. Heartbeats, usage and online players of the moment are in memory only, because nodes send them again.

## Threads

Controller and agent run blocking code on virtual threads: one for each request, connection and task. That keeps the code simple to read. On
Java 21 it demands one rule, which is explained in [DEVELOPMENT.md](DEVELOPMENT.md#virtual-threads).

The plugins never do network or file work on the main thread of a server. Messages arrive on a thread of their own, and what needs the server's API is handed to its scheduler.

## Extension

| What | How |
| --- | --- |
| Controller: integrations, endpoints, placement, proxy strategies, alerts | [Modules](DEVELOPMENT.md#modules) |
| Proxies: choice of a server for a player | [Routing strategies](VELOCITY.md#api-for-plugins) |
| Servers: everything about the network in your plugin | [Bridge API](BRIDGE.md#api-for-plugins) |
| Programs outside | [REST API](API.md), [Java SDK](DEVELOPMENT.md#sdk), Redis events |
