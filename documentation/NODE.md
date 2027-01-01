# Node agent

A node agent runs on each root server. It downloads software, assembles the files of servers and proxies, starts and watches them, and
reports to the controller. It connects to the controller by itself, so a root server needs no open port for it.

[Installation](INSTALLATION.md#root-servers) · [Settings](CONFIGURATION.md#node-agent) · [How it works](ARCHITECTURE.md#node)

- [Everyday commands](#everyday-commands)
- [Consoles with screen](#consoles-with-screen)
- [Restart, shutdown and failure](#restart-shutdown-and-failure)
- [Files](#files)
- [Addresses and limits](#addresses-and-limits)
- [Maintenance of a machine](#maintenance-of-a-machine)
- [Software and Java](#software-and-java)
- [Persistent servers](#persistent-servers)
- [Backups of persistent servers](#backups-of-persistent-servers)

## Everyday commands

```sh
systemctl status aether-node
journalctl -u aether-node -f          # or from anywhere: aether node logs NAME
sudo systemctl restart aether-node    # servers keep running; or: aether node restart NAME
aether root info NAME
sudo aether-node screen Lobby-1        # console of a server on this machine
sudo aether-node update               # installs the newest release; servers keep running
```

`aether-node enroll --controller HOST:PORT` joins a cloud. It needs a token, which `aether root register` and `aether root enroll` print.

| Exit code | |
| --- | --- |
| 75 | A restart was requested by the controller. systemd starts it again |
| 78 | Not enrolled, or the configuration is wrong. systemd does not start it again |

## Consoles with screen

Every running server and proxy has a session of GNU Screen on its root server, with its own name:

```sh
sudo aether-node screen            # names of all sessions on this machine
sudo aether-node screen Lobby-1    # open the console of Lobby-1
```

| Key | |
| --- | --- |
| Ctrl-A, then D | Leave the console. The server keeps running |
| Ctrl-A, then Esc | Scroll with the arrow keys and Page Up; Esc again ends it |
| Arrow up | Earlier commands |

You see the last 1,000 lines and everything new, and what you type goes to the server, one command per line. Several people can open the same console, and the
one in the dashboard keeps working. Ctrl-C does nothing. The server does not run inside of the session: if you end the session, only the window is gone, and a new one is there within
a minute. When the server stops, its session ends too.

The sessions belong to the user `aether-node`. To use `screen` itself, for example in scripts, name the user and the directory:

```sh
sudo -u aether-node SCREENDIR=/var/lib/aether-node/screens screen -ls
sudo -u aether-node SCREENDIR=/var/lib/aether-node/screens screen -x Lobby-1
```

In a container: `docker compose -f node.compose.yml exec node /opt/aether/node/bin/aether-node screen Lobby-1`.

The installer installs `screen`. If it is missing, run `sudo apt-get install screen`, and the sessions appear within a minute. Servers that were started by an agent before version 1.2 get
theirs with their next start. Commands typed here are not in the [audit log](SECURITY.md#audit-log).

## Restart, shutdown and failure

| | What happens to servers |
| --- | --- |
| The agent restarts, is upgraded or crashes | They keep running. The agent finds them again |
| The controller cannot be reached | They keep running. The agent tries again with growing pauses, and proxies keep routing players with what they know |
| The machine shuts down or restarts | The agent warns players, moves them away and stops every server with time to save, up to 90 seconds. After the start the controller brings everything back |
| The machine fails | After `cluster.unreachable-after-seconds` the controller applies the recovery policy of each group: replace on other roots, or wait |
| The machine comes back after its servers were replaced | Leftovers are stopped, so no server exists twice |

A server that crashes is started again after 5 seconds, then after longer pauses, and stays off after `recovery.max-crashes`. The last lines
of its console are kept in a crash report.

## Files

`/var/lib/aether-node`, readable only for the user `aether-node`:

| | |
| --- | --- |
| `instances/<id>` | Working directory of a server or proxy |
| `consoles` | What servers print (`.log`), and the named pipes they read commands from (`.in`) |
| `screens` | Sockets of the [screen sessions](#consoles-with-screen) |
| `software` | Downloaded jars, checked by their SHA-256 |
| `templates` | Your templates with the storage `NODE_LOCAL` |
| `backups` | [Backups of persistent servers](#backups-of-persistent-servers), unless `backups-directory` names another place |
| `discarded` | Files of persistent servers that the controller did not know, see [recovery](INSTALLATION.md#backup-and-recovery), and of servers that are [no longer persistent](#persistent-servers). AETHER never deletes them. Do it yourself when you are sure |
| `identity.json` | Who this node is, with its private key. A copy of it on another machine is not a second node but a conflict |

All servers of a root run as the user `aether-node`. A plugin on one of them can read the files of the others and of the agent, so
[use separate roots](SECURITY.md#servers-and-plugins) for servers you do not trust equally.

## Addresses and limits

Proxies reach servers in this order: on the same root over the machine itself; in the same `network` over the private address; otherwise over
the public address. Servers listen on all addresses of the machine, so [close their ports](SECURITY.md#firewall) for everyone but your
proxies. Someone who gets through anyway is refused by the server, because it only accepts players that a proxy of your network vouches for.

The controller places a server only where all of this fits: memory (`ram-limit` within the memory of the machine without
`reservedMemoryMb`), processor (`cpu-limit`, shared up to `cpuOvercommit` times), disk, a free port, and the [placement](CONFIGURATION.md#groups)
of the group. Among those it prefers roots with a higher priority, with fewer servers of the same group, and with less load.

`cpu-limit` sets how many cores Java uses and how many are reserved. It is not a hard limit of the system.

## Maintenance of a machine

```sh
aether root drain eu-1            # new servers go elsewhere, and those here end as soon as they are empty
aether server list --root eu-1    # wait until nothing is left
sudo reboot
aether root enable eu-1
```

A draining server gets no new players. It ends when it is empty and another server of its group runs, or after
`cluster.drain-timeout-seconds` (10 minutes); players who are still there are then moved. Persistent servers keep running during a drain,
because their files are here: stop them yourself, or let the shutdown of the machine do it.

`aether root maintenance` only keeps new servers away. `aether root disable` does that as well, takes proxies on the root out of DNS and
raises no alerts for it, for a machine that is out of use for longer. Servers that still run there are not stopped.

## Software and Java

Paper and Velocity come from PaperMC, Purpur from PurpurMC, always the newest stable build unless the group sets `build`. A new Minecraft
version often has no stable build in its first weeks; then either wait or set `software.allow-experimental`.

A machine without access to these services uses `software.local-directory` with files such as `paper-1.21.11.jar`. Paper still downloads the
Minecraft server from Mojang at its first start, unless you use a jar that was already unpacked.

| Minecraft | Velocity | Java |
| --- | --- | --- |
| 1.21 to 1.21.11 | 3.x | 21 or newer |
| 26.1 to 26.3 | 4.x | 25 or newer |

The agent looks for Java in
`java-homes`, `/usr/lib/jvm` and `/opt/java`, and takes the oldest release that fits.

## Persistent servers

Servers of a group with `persistent: true` keep their files and stay on their root, for example for a survival world. They are stopped and
started, but never scaled, moved or replaced by themselves, because that would mean an empty world. If their root fails, they wait for it.
[Back them up](#backups-of-persistent-servers).

`persistent` can be changed at any time, in the dashboard with *Keep files between starts* or in the file of the group:

- **On**: servers keep the files they have now, also those that are running. Automatic scaling and a fixed number of servers have to be off.
- **Off**: nothing changes until a server starts the next time, also after a crash. Its files are then moved to `discarded/<name>-<id>` on
  its root, and it begins with fresh ones, possibly on another root. Until then you can switch back without any effect. Because the world is
  gone for players, the change has to be confirmed: in the dashboard, with `aether group apply FILE --set-files-aside`, or with
  `?setFilesAside=true` in the API. Scheduled backups end with it: the dashboard does that by itself, in a file set `backup.interval-hours` to 0. Existing backups stay.

To bring a world back, switch the group on again, stop the server, copy the files from `discarded` into `instances/<id>` with the owner
`aether-node`, and start it. Agents before version 1.2 cannot do this for servers that are running: [upgrade](INSTALLATION.md#upgrades) them first.

## Backups of persistent servers

A backup is a copy of all files of a persistent server or proxy. Players can stay on it meanwhile.

```sh
aether backup create Survival-1 --note "before the update"
aether backup list --server Survival-1
```

In the dashboard, a persistent server has the tab *Backups*, and the page *Backups* shows all of them. For a schedule, set it in the
[group](CONFIGURATION.md#groups):

```yaml
persistent: true
backup:
  interval-hours: 24
  time: "04:00"
  keep: 7
```

The hours are counted on from this time of day, in the time zone of the controller; weekly backups (168) are made on Mondays. A schedule that is
new begins at once. A stopped server is not copied again until it has run. Older backups are deleted when there are more than `keep`, except those made by hand. If a scheduled
backup fails, the alert `backup-failed` is raised, and the next attempt follows after an hour.

**What happens.** Paper and Purpur write their worlds to the disk and pause saving until the copy is finished. Players may notice a short stutter at the beginning. Only one
backup runs at a time on a root. Caches, downloaded libraries and logs are left out, see `backup.exclude`. A server that is started while its files are copied waits until that is done, and stopping
a server ends its backup.

**Warnings** on a backup say what may be wrong with it, for example that a file of a plugin changed while it was copied. For a copy without any doubt, stop the server first. AETHER does not know how
[custom servers](CONFIGURATION.md#custom-servers) pause saving, so stop those. Databases outside of the server, such as MySQL, are not part of a backup.

### Restore

The server has to be stopped. All its files are replaced:

```sh
aether server stop Survival-1
aether backup restore <id>
aether server start Survival-1
```

The files from before are backed up first, so that you can go back; `--discard-current` leaves that out. If the archive is damaged or there is not enough space, nothing is replaced.

Backups stay when their server or its group is deleted. Create a persistent server with `--no-start` and restore to it with `--to NAME`. A world cannot be restored to a group with an older
Minecraft version.

### Keep backups on another machine

By default, backups are in `/var/lib/aether-node/backups`. They help against mistakes and broken plugins, but not when the disk fails. Mount a disk or a network share, let the user `aether-node` write to
it, and name a directory on it in `/etc/aether/node.yml`:

```yaml
backups-directory: /mnt/backups/aether
```

The service may only write to its own directory, so allow the new one with `sudo systemctl edit aether-node`:

```ini
[Service]
ReadWritePaths=-/mnt/backups/aether
```

Then run `sudo systemctl restart aether-node`. Move the content of the old directory yourself. In a container, mount the directory as a volume and set `AETHER_NODE_BACKUPS_DIRECTORY`.

Nodes that use the same directory can restore each other's backups. If the directory is missing, for example because it is not mounted, backups fail instead of filling the wrong disk.

An archive is a ZIP file, `<server id>/<backup id>.zip`, with its description in the `.json` file next to it. You can open or copy it without AETHER. It contains the secrets of the server, so keep it as carefully as
the server itself.
