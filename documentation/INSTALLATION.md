# Installation

AETHER has two programs. The **controller** manages the network and serves the dashboard. A **node agent** runs on each root server, which
is what AETHER calls a machine with Minecraft servers or proxies. Both can share a machine, and more root servers can join at any time.

- [Requirements](#requirements)
- [One command](#one-command)
- [Controller](#controller)
- [First sign-in](#first-sign-in)
- [Cloudflare Tunnel](#cloudflare-tunnel)
- [HTTPS](#https)
- [Root servers](#root-servers)
- [First servers and proxy](#first-servers-and-proxy)
- [Docker](#docker)
- [Upgrades](#upgrades)
- [Backup and recovery](#backup-and-recovery)
- [Other systems](#other-systems)
- [Uninstall](#uninstall)

## Requirements

| | Controller | Root server |
| --- | --- | --- |
| System | Debian 12 or newer, Ubuntu 22.04 or newer, [Docker](#docker), or [another Linux](#other-systems) | The same |
| Memory | 1 GB together with PostgreSQL | 1 GB for the system and the agent, plus what your servers need |
| Java | 21 | 21 for Minecraft 1.21, 25 for Minecraft 26.1 and newer |
| Database | PostgreSQL 14 or newer | none |
| Redis | Optional, see [CONTROLLER.md](CONTROLLER.md#redis) | none |

The installers set up Java and PostgreSQL. Where the system has no package of the needed Java release, they add the repository of
[Eclipse Temurin](https://adoptium.net).

**Ports**

| Port | On | Open for |
| --- | --- | --- |
| 443 | Controller | People who use the dashboard, after you have set up [HTTPS](#https). Not needed with a [Cloudflare Tunnel](#cloudflare-tunnel) |
| 7420 | Controller | Root servers. The connection is encrypted, and both sides prove who they are |
| 25565, or the ports of your proxy groups | Root servers with proxies | Players |
| 30000 to 30999, or the range of the root | Root servers with Minecraft servers | Root servers with proxies only, never everyone |

Root servers connect to the controller, never the other way round, so a root server needs no open port for AETHER itself.

## One command

On Debian or Ubuntu, this installs the latest release:

```sh
curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash
```

The machine gets the controller with its dashboard and PostgreSQL, and becomes the first root server. Continue with the [first sign-in](#first-sign-in).

To add another machine, choose **Roots → Add root** in the dashboard and run this on it. It asks for the token from the dashboard:

```sh
curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash -s -- --controller cloud.example.com:7420
```

| Option | |
| --- | --- |
| `--controller HOST:PORT` | Only make this machine a root server of that controller |
| `--token TOKEN` | Token for `--controller`, instead of the question |
| `--controller-only` | Install the controller, but do not make this machine a root server |
| `--advertise HOST:PORT` | Address under which other root servers reach this controller. Players also use this host for proxies on this machine. Set it if the machine is behind a router or has a name |
| `--with-redis` | Also install Redis |
| `--version VERSION` | This release instead of the latest. New root servers should not have a newer one than the controller |

The script downloads the archives of the release from GitHub, compares them with `SHA256SUMS`, and runs the installers from the sections below, so the
result is the same. It asks for administrator rights with `sudo`. If something fails, correct it and run it again; what is already there stays. On a machine
that has AETHER it changes nothing, see [Upgrades](#upgrades). To read it before you run it, open
[the address](https://shvquu.github.io/aethercloud/install.sh) or [the source](../scripts/get.sh).

## Controller

For a PostgreSQL of your own, or without the script: download `aether-controller-<version>.tar.gz` and `SHA256SUMS` from the
[releases](https://github.com/Shvquu/aethercloud/releases), or [build them](DEVELOPMENT.md#releases). Then:

```sh
sha256sum --check --ignore-missing SHA256SUMS
tar -xzf aether-controller-*.tar.gz
cd aether-controller-*/
sudo ./install.sh --advertise cloud.example.com:7420
```

Or take `aether-<version>.zip`, which holds the controller, the node agent and the command line in one file. Unpack it with `unzip`, which keeps the
scripts executable, and run the same installer in its directory `controller`, or `node` on a [root server](#root-servers).

`--advertise` is the address under which root servers reach this machine. Without it, the installer takes the address the machine uses for
the internet.

| Option | |
| --- | --- |
| `--database-url URL`, `--database-user NAME`, `--database-password-file FILE` | Use a PostgreSQL that you already have, such as `jdbc:postgresql://db.example.com:5432/aether?sslmode=verify-full`. The user must own the database |
| `--with-redis` | Also install Redis |
| `--no-start` | Install without starting |

| Installed | |
| --- | --- |
| `/etc/aether/controller.yml`, `controller.env`, `database-password` | [Configuration](CONFIGURATION.md#controller) |
| `/opt/aether/controller` | Link to the current release in `/opt/aether/releases` |
| `/opt/aether/modules` | Modules |
| `/var/lib/aether-controller` | Keys and template archives |
| `aether-controller.service` | Runs as the user `aether-controller`. Log: `journalctl -u aether-controller` |
| `/usr/local/bin/aether` | The [command line](CLI.md) |
| `aether-tunnel.service` | Only with a [Cloudflare Tunnel](#cloudflare-tunnel). Runs as the user `aether-tunnel` |

## First sign-in

The account is called `admin`. Its password was generated at the first start:

```sh
sudo cat /var/lib/aether-controller/initial-admin-password
```

The dashboard listens only on the machine itself at first. To open it on another computer, use a [Cloudflare Tunnel](#cloudflare-tunnel), set up
[HTTPS](#https), or go through SSH and open <http://localhost:7400>:

```sh
ssh -L 7400:127.0.0.1:7400 user@cloud.example.com
```

Change the password under your name in the dashboard. The file with the first password is of no use after that; delete it.

Paper and Purpur need your agreement to the [Minecraft EULA](https://aka.ms/MinecraftEULA). Read it, then accept it in the dashboard
under Settings, or with:

```sh
aether login --url http://127.0.0.1:7400
aether settings --accept-eula
```

## Cloudflare Tunnel

The quickest way to the dashboard from everywhere. The controller's machine connects to Cloudflare, and Cloudflare passes visitors on, with HTTPS and without
an open port:

```sh
sudo aether tunnel start
```

This needs no account and prints an address like `https://four-random-words.trycloudflare.com`. It is meant for trying things out: the address
changes with every start of the tunnel or the machine, and Cloudflare promises nothing about how long it works. `aether tunnel status` shows the current one.

**With a domain that is at Cloudflare**, the address stays, also with a free account:

```sh
sudo aether tunnel start --hostname cloud.example.com
```

The command prints a link. Open it on any computer, sign in and choose the domain. The tunnel and the DNS record are then created for you. The right to change the
domain is deleted from the machine afterwards; only the key of this one tunnel stays, in `/var/lib/aether-tunnel`.

**With a tunnel from Cloudflare's dashboard**: create it under *Networks → Tunnels*, and run `sudo aether tunnel start --token`. It asks for the token, or for the
whole command that Cloudflare shows. In the tunnel, add a public hostname (Cloudflare also calls it a published application) with the service `http://127.0.0.1:7400`.

| | |
| --- | --- |
| `aether tunnel status` | Is it connected, and at which address? |
| `sudo aether tunnel stop` | Only this machine reaches the dashboard again. A tunnel and DNS record of your own stay at Cloudflare until you delete them there |
| `journalctl -u aether-tunnel` | Log |
| `/etc/aether/tunnel.env` | Settings, written by `start` |

- The first start installs `cloudflared` from Cloudflare's package repository, so `apt upgrade` updates it. A new version runs after `sudo systemctl restart aether-tunnel`.
- It also adds the tunnel to `security.trusted-proxies` and restarts the controller once, so that the audit log and the limits for sign-ins see the addresses of visitors.
- Everyone who knows the address sees the sign-in, so change the first password. For a name of your own,
  [Cloudflare Access](https://developers.cloudflare.com/cloudflare-one/access-controls/policies/) can ask for a second sign-in before it.
- Cloudflare can read the traffic, as with every website behind it. It limits the size of an upload, on the free plan to 100 MB. Upload larger templates on the machine itself, or through SSH.
- The machine needs outgoing connections to the ports 443 and 7844.
- Players and root servers do not use the tunnel. It is for the dashboard, the API and the command line: `aether login --url https://cloud.example.com`.

With [Docker](#docker), start the tunnel together with the controller. Without `TUNNEL_TOKEN` in `.env` it gets a random address, which is in its log. With one, enter
`http://controller:7400` as the service at Cloudflare:

```sh
docker compose --profile tunnel up -d
docker compose logs tunnel | grep trycloudflare.com
```

## HTTPS

For an address of your own without Cloudflare, put a web server in front of the controller, on the same machine:

- **Caddy** gets a certificate by itself: [Caddyfile](../deployment/examples/Caddyfile)
- **nginx** with a certificate of yours: [nginx.conf](../deployment/examples/nginx.conf)

Change `cloud.example.com` in the example, and tell the controller about the web server so that it sees the addresses of clients:

```yaml
security:
  trusted-proxies: [127.0.0.1]
```

Without a web server, the controller can use a certificate itself:

```yaml
http:
  bind: 0.0.0.0
  port: 7443
  certificate: /etc/aether/tls/fullchain.pem
  key: /etc/aether/tls/privkey.pem
```

The user `aether-controller` must be able to read both files. Restart the controller after a certificate was renewed. Do not serve the
dashboard to other machines without HTTPS: passwords would travel in plain text.

## Root servers

1. In the dashboard choose **Roots → Add root**, or run `aether root register eu-1 --region eu`. You get an address and a token, which
   works once and for 24 hours.
2. On the root server, unpack `aether-node-<version>.tar.gz` and run:

   ```sh
   sudo ./install.sh --controller cloud.example.com:7420
   ```

   It asks for the token. In a script, use `--token-file FILE`.

The token contains the fingerprint of the controller, so the agent cannot be tricked into joining a wrong one. It creates a key of its own
and never sends it.

Repeat this for each machine. For a network with several machines, two settings of a root matter:

- **Public address**: where players reach proxies on it.
- **Private address** and **network**: roots in the same private network give the same network name, and proxies then reach servers through
  the private addresses. Otherwise they use the public one, so [close the ports](SECURITY.md#firewall) of servers for everyone else.

| Installed | |
| --- | --- |
| `/etc/aether/node.yml`, `node.env` | [Configuration](CONFIGURATION.md#node-agent) |
| `/opt/aether/node`, `/opt/aether/plugins` | Current release, and the plugins it puts into servers |
| `/var/lib/aether-node` | Files of servers, downloads and the identity of the node |
| `aether-node.service` | Runs as the user `aether-node`. Log: `journalctl -u aether-node` |

## First servers and proxy

```sh
aether group create Lobby --minecraft 1.21.11 --min 2 --max 10 --memory 2048 --scaling --initial
aether proxy group apply proxy.yml
aether monitor
```

with this `proxy.yml`:

```yaml
name: Proxy
type: VELOCITY
min-servers: 1
ports:
  start: 25565
  end: 25565
```

AETHER downloads Paper and Velocity, connects them with player forwarding and starts them. Players join at the public address of the root.
With a proxy on several roots, continue with [VELOCITY.md](VELOCITY.md#several-proxies) and [CLOUDFLARE.md](CLOUDFLARE.md).

## Docker

The images are built from the release files:

```sh
./gradlew dist
docker build -f deployment/docker/controller.Dockerfile -t aether-controller build/dist
docker build -f deployment/docker/node.Dockerfile -t aether-node build/dist
```

Releases also publish them as `ghcr.io/shvquu/aethercloud/controller` and `ghcr.io/shvquu/aethercloud/node`; set `CONTROLLER_IMAGE` and
`NODE_IMAGE` to use those.

```sh
cd deployment/docker
cp .env.example .env     # set DATABASE_PASSWORD and ADVERTISE
docker compose up -d
docker compose exec controller cat /var/lib/aether-controller/initial-admin-password
```

For a root server, on the same or another machine, enter `ENROLL_CONTROLLER` and `ENROLL_TOKEN` in `.env`:

```sh
docker compose -f node.compose.yml up -d
```

Servers run inside the node container. They stop with it, properly and with time to save, so prefer the installer on machines where servers
should run on during an upgrade of the agent. All data is in the volumes `aether_database`, `aether_controller` and `aether-node_node`.

## Upgrades

Read [CHANGELOG.md](../CHANGELOG.md). Then one command downloads the newest release and installs it, first on the controller, then on each root server:

```sh
sudo aether update               # on the controller
sudo aether-node update          # on each root server
```

If controller and node agent share a machine, either command upgrades both. It compares the downloads with `SHA256SUMS` before it changes anything.

| Option | |
| --- | --- |
| `--check` | Only show whether there is a newer release. Works without `sudo` |
| `--to VERSION` | Install this release instead of the newest one, for example a pre-release or the one before |
| `--no-backup` | Do not save a backup of the controller first |

Release 1.0.0 does not have the command yet, and some machines cannot reach GitHub. There, download and unpack the new release as for the
[installation](#controller), and run its script. The result is the same:

```sh
sudo ./upgrade.sh
```

- The controller saves a [backup](#backup-and-recovery), switches to the new release and checks its health. If it does not become healthy,
  the script returns to the old release. Servers, proxies and players notice nothing; the dashboard is away for some seconds.
- The node agent restarts alone. Servers keep running, and use new versions of the plugins after their next restart.
- Agents of the previous minor version work with a new controller, so there is no hurry between machines.

With Docker, build or pull the new images and run `docker compose up -d` again. Save the database first:
`docker compose exec database pg_dump -U aether -Fc aether > aether.dump`.

A release only adds to the database, so the release before it still works with the result, and the automatic return to the old release loses
nothing. To go back by more than one minor version, install the old release and restore the backup from before the upgrade.

## Backup and recovery

**Controller**

```sh
sudo /opt/aether/controller/backup.sh              # to /var/backups/aether
sudo /opt/aether/controller/backup.sh /mnt/backup
```

The file holds the database, the master key, the TLS identity, templates, modules and the configuration. It is as secret as the controller
itself. Keep copies on another machine. Every night, for example, in `/etc/cron.d/aether-backup`:

```
15 4 * * * root /opt/aether/controller/backup.sh && find /var/backups/aether -name '*.tar.gz' -mtime +14 -delete
```

To restore on a new machine, install the same release without starting it, then restore:

```sh
sudo ./install.sh --no-start --advertise cloud.example.com:7420
sudo /opt/aether/controller/restore.sh aether-controller-20261231-041500.tar.gz
```

If the controller has a new address, set it as `controllers` in `/etc/aether/node.yml` of each root server. Nodes recognize the restored
controller by its identity and reconnect by themselves. A [Cloudflare Tunnel](#cloudflare-tunnel) is not part of the backup; start it again with the same options. Changes that were made after the backup are lost, and nodes stop servers that the
restored controller does not know. The files of ordinary ones are deleted. Files of persistent ones are kept on the root server in
`/var/lib/aether-node/discarded/<name>-<id>`; create a server with `--no-start` and copy them into its directory to use them again.

**Persistent servers** are backed up by their nodes, by hand or on a schedule, see
[Backups of persistent servers](NODE.md#backups-of-persistent-servers). They lie on the same machine unless you
[choose another directory](NODE.md#keep-backups-on-another-machine).

To move a persistent server to another machine, let both nodes use the same backups directory. Then create a server on the new root and
restore the backup to it:

```sh
aether server stop Survival-1
aether backup create Survival-1
aether server create Survival --root eu-2 --no-start
aether backup restore <id> --to Survival-2
aether server start Survival-2
```

Without a common directory, copy the files by hand from `/var/lib/aether-node/instances/<id>` to the directory of the new server, with the owner
`aether-node`; `aether server info NAME` shows the id. Delete the old server when the new one is as it should be.

**A root server that is lost for good**: servers of ordinary groups are replaced on other roots by themselves. Remove the root with
`aether root delete NAME --force`. For a machine that was reinstalled, `aether root enroll NAME` prints a new join command.

## Other systems

The programs need only Linux and Java, but the installers know only Debian and Ubuntu. On others, do by hand what they do:

1. Install Java 21 (and 25 on root servers with Minecraft 26.1 or newer), on root servers `screen` if you want [consoles in the terminal](NODE.md#consoles-with-screen), and create the users `aether-controller` or `aether-node`, with
   `/var/lib/aether-controller` or `/var/lib/aether-node` as home directory that only they can read.
2. Unpack the release to `/opt/aether/controller` or `/opt/aether/node`. Link `/opt/aether/dashboard` to `controller/dashboard`,
   `/opt/aether/plugins` to `node/plugins`, and copy `controller/modules` to `/opt/aether/modules`.
3. Create a PostgreSQL database and a user that owns it.
4. Put `config/controller.yml` or `config/node.yml` into `/etc/aether`, fill it in, and make it readable for the user only.
5. Install the unit from `systemd/`. Set `JAVA_HOME` in `/etc/aether/controller.env` or `node.env` if `java` is another release.
6. On a root server, run `aether-node enroll --controller HOST:PORT` as `aether-node`, then start the service.

Windows and macOS run the [command line](CLI.md) and are fine for development, but root servers need Linux.

## Uninstall

On a root server, first move its servers away with `aether root drain NAME`, wait until it is empty, and remove it with `aether root delete NAME`.

```sh
sudo systemctl disable --now aether-node
pgrep -u aether-node -a                       # servers that still run; stop them with aether
sudo rm -rf /opt/aether/node /opt/aether/plugins /opt/aether/releases/node-* /etc/systemd/system/aether-node.service /usr/local/bin/aether-node
```

On the controller:

```sh
sudo aether tunnel stop                       # only if you use a Cloudflare Tunnel
sudo systemctl disable --now aether-controller
sudo rm -rf /opt/aether/controller /opt/aether/dashboard /opt/aether/modules /opt/aether/releases/controller-* \
    /etc/systemd/system/aether-controller.service /etc/systemd/system/aether-tunnel.service /usr/local/bin/aether
```

This keeps configuration, data and database. To delete them as well, for good: `/etc/aether`, `/var/lib/aether-controller`,
`/var/lib/aether-node`, `/var/lib/aether-tunnel`, `/var/backups/aether`, and in PostgreSQL the database and the role `aether`.
