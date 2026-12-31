<h1 align="center">AETHER CloudSystem</h1>

<p align="center"><b>One Cloud. Every Server.</b><br>Runs Minecraft networks of any size, on any number of machines.</p>

<p align="center">
<a href="https://github.com/Shvquu/aethercloud/actions/workflows/build.yml"><img src="https://github.com/Shvquu/aethercloud/actions/workflows/build.yml/badge.svg" alt="Build"></a>
<a href="https://github.com/Shvquu/aethercloud/actions/workflows/security.yml"><img src="https://github.com/Shvquu/aethercloud/actions/workflows/security.yml/badge.svg" alt="Security"></a>
</p>

![The dashboard of AETHER: an overview of a network with its root servers, players and alerts](documentation/images/overview.png)

You say which servers and proxies your network should have. AETHER decides where they run, downloads the software, puts their files together, starts them, connects them
with the proxies, adds more when players come, and replaces them when a machine fails.

- **Many machines, one network.** Every root server runs a small agent. Servers find a place by memory, processor, region and your own rules.
- **Several proxies on several machines.** All are equal. Players are handed over when one stops, and DNS at Cloudflare follows if you like.
- **Players do not notice.** The controller and the agents can restart or be upgraded while servers and proxies run on.
- **Scaling** by players and load, **templates** with versions and rolling updates, **persistent servers** whose worlds are never replaced, with backups on a schedule.
- **Dashboard, command line, REST API, WebSocket, Java SDK**, and APIs for your plugins and modules.
- **Safe by default**: encrypted connections, keys instead of passwords between machines, roles, tokens with limits, and an audit log.

| | |
| --- | --- |
| Minecraft | 1.21 to 1.21.11, 26.1 to 26.3 |
| Servers | Paper, Purpur, or a jar of your own |
| Proxies | Velocity 3.4 and newer, 4.x |
| Runs on | Debian, Ubuntu, Docker, and other Linux systems by hand |
| Needs | Java 21 (25 for Minecraft 26), PostgreSQL; the installer brings both |

## Start

One command on Debian or Ubuntu installs everything: the controller with its dashboard and database, and the node agent that runs servers on this machine.

```sh
curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash
```

It ends with the address of the dashboard and where the first password is. For more machines, add a root in the dashboard and run on each:

```sh
curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash -s -- --controller cloud.example.com:7420
```

To install [from an archive](documentation/INSTALLATION.md#controller) instead, take one from the [releases](https://github.com/Shvquu/aethercloud/releases).

Then create a lobby and a proxy:

```sh
aether login --url http://127.0.0.1:7400
aether settings --accept-eula        # you accept the Minecraft EULA: https://aka.ms/MinecraftEULA
aether group create Lobby --minecraft 1.21.11 --min 2 --max 10 --scaling --initial
aether proxy group create Proxy --min 1
aether monitor
```

[INSTALLATION.md](documentation/INSTALLATION.md) has the details: the dashboard from other computers (`sudo aether tunnel start`), HTTPS, more machines, Docker, upgrades and backups.

## Build with it

The APIs for plugins and modules and the Java SDK are in a public Maven repository, without an account or token:

```kotlin
repositories { maven("https://shvquu.github.io/aethercloud") }
dependencies { compileOnly("cloud.aether:aether-bridge-api:VERSION") }
```

[LIBRARIES.md](documentation/LIBRARIES.md) shows all libraries, with Gradle and Maven.

## Documentation

| Run it | Use it | Build on it |
| --- | --- | --- |
| [Installation](documentation/INSTALLATION.md) | [Configuration](documentation/CONFIGURATION.md) | [Architecture](documentation/ARCHITECTURE.md) |
| [Controller](documentation/CONTROLLER.md) | [Command line](documentation/CLI.md) | [REST API and events](documentation/API.md) |
| [Node agent](documentation/NODE.md) | [Velocity and AETHER-Proxy](documentation/VELOCITY.md) | [SDK and modules](documentation/DEVELOPMENT.md) |
| [Security](documentation/SECURITY.md) | [Cloudflare](documentation/CLOUDFLARE.md) | [API for plugins](documentation/BRIDGE.md) |
| [Troubleshooting](documentation/TROUBLESHOOTING.md) | [Changelog](CHANGELOG.md) | [Libraries for Gradle and Maven](documentation/LIBRARIES.md) |
| | | [Decision records](documentation/adr/README.md) |

[Project status](PROJECT_STATUS.md) · [Contributing](CONTRIBUTING.md)

AETHER is free software under the [MIT License](LICENSE).

AETHER is not an official Minecraft product. It is not approved by or associated with Mojang or Microsoft, nor with PaperMC, PurpurMC or Cloudflare.
