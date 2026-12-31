# Node agent

A node agent runs on each root server. It downloads software, assembles the files of servers and proxies, starts and watches them, and
reports to the controller. It connects to the controller by itself, so a root server needs no open port for it.

[Installation](INSTALLATION.md#root-servers) · [Settings](CONFIGURATION.md#node-agent) · [How it works](ARCHITECTURE.md#node)

- [Everyday commands](#everyday-commands)
- [Restart, shutdown and failure](#restart-shutdown-and-failure)
- [Files](#files)
- [Addresses and limits](#addresses-and-limits)
- [Maintenance of a machine](#maintenance-of-a-machine)
- [Software and Java](#software-and-java)
- [Persistent servers](#persistent-servers)

## Everyday commands

```sh
systemctl status aether-node
journalctl -u aether-node -f          # or from anywhere: aether node logs NAME
sudo systemctl restart aether-node    # servers keep running; or: aether node restart NAME
aether root info NAME
sudo aether-node update               # installs the newest release; servers keep running
```

`aether-node enroll --controller HOST:PORT` joins a cloud. It needs a token, which `aether root register` and `aether root enroll` print.

| Exit code | |
| --- | --- |
| 75 | A restart was requested by the controller. systemd starts it again |
| 78 | Not enrolled, or the configuration is wrong. systemd does not start it again |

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
| `consoles` | What servers print |
| `software` | Downloaded jars, checked by their SHA-256 |
| `templates` | Your templates with the storage `NODE_LOCAL` |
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
[Back up their files](INSTALLATION.md#backup-and-recovery); AETHER keeps no copy.

`persistent` can be changed at any time, in the dashboard with *Keep files between starts* or in the file of the group:

- **On**: servers keep the files they have now, also those that are running. Automatic scaling and a fixed number of servers have to be off.
- **Off**: nothing changes until a server starts the next time, also after a crash. Its files are then moved to `discarded/<name>-<id>` on
  its root, and it begins with fresh ones, possibly on another root. Until then you can switch back without any effect. Because the world is
  gone for players, the change has to be confirmed: in the dashboard, with `aether group apply FILE --set-files-aside`, or with
  `?setFilesAside=true` in the API.

To bring a world back, switch the group on again, stop the server, copy the files from `discarded` into `instances/<id>` with the owner
`aether-node`, and start it. Agents of version 1.0 cannot do this for servers that are running: [upgrade](INSTALLATION.md#upgrades) them first.
