# Troubleshooting

Begin with `aether diagnostics`, or *Monitoring → Diagnostics* in the dashboard. It finds the usual mistakes and says how to correct them. If the controller itself does not run,
`journalctl -u aether-controller -n 50` shows why.

- [Controller](#controller)
- [Sign-in and dashboard](#sign-in-and-dashboard)
- [Root servers](#root-servers)
- [Servers do not start](#servers-do-not-start)
- [Players](#players)
- [Templates](#templates)
- [Backups](#backups)
- [Asking for help](#asking-for-help)

## Controller

**It does not start, exit code 78.** The configuration is wrong. The last lines of the log name the setting. An unknown key is an error too, which is usually a typing mistake
or wrong indentation.

**It waits for the database or ends with a connection error.** Check `database` in `/etc/aether/controller.yml`, then try the same by hand:

```sh
sudo sh -c 'PGPASSWORD=$(cat /etc/aether/database-password) psql -h 127.0.0.1 -U aether aether -c "SELECT 1"'
```

**It ends with code 70 now and then.** It lost its lock in the database, because the database restarted or did not answer for some seconds. systemd starts it again. If it happens often, look at the
load and the disk of the database.

**"Another controller leads".** That is right if you run several. If not, an old process is still there: `pgrep -af aether-controller`. The lock ends with its connection.

**The API answers 503 `NOT_LEADER`.** You reached a standby controller. See [Several controllers](CONTROLLER.md#several-controllers).

## Sign-in and dashboard

**The page cannot be reached from another computer.** Intended at first: the controller listens on 127.0.0.1 until you set up [HTTPS](INSTALLATION.md#https) or a [Cloudflare Tunnel](INSTALLATION.md#cloudflare-tunnel).
The second takes one command: `sudo aether tunnel start`.

**The sign-in succeeds, but the next page asks again.** The browser does not send the cookie, because the page was opened with plain `http://` at an address that is not `localhost`. Use HTTPS or
a tunnel.

**"Too many requests" at the sign-in.** Ten attempts per minute for an account or address. Wait a minute. If this happens to everyone behind a web server, `security.trusted-proxies` is missing, so the controller takes
all visitors for one.

**The dashboard does not update by itself.** The web server in front does not pass on WebSocket connections. Compare it with the [examples](INSTALLATION.md#https).

**The address of the Cloudflare Tunnel does not work.** `aether tunnel status` shows whether the tunnel is connected, and the current address: a random one changes with every start. A new address can take some
minutes to be known everywhere. If the tunnel is not connected, `journalctl -u aether-tunnel -n 30` shows why; often a firewall blocks outgoing connections to port 7844. The page of Cloudflare with "502" means
that the controller does not run, or that the service entered at Cloudflare is not `http://127.0.0.1:7400`.

**An upload ends with 413 behind Cloudflare.** Cloudflare limits the size, on the free plan to 100 MB. Upload on the controller's machine: `aether login --url http://127.0.0.1:7400`, then `aether template upload`.

**Password forgotten.** See [CONTROLLER.md](CONTROLLER.md#everyday-commands).

## Root servers

`aether node logs NAME` shows the log of an agent that is connected. Otherwise look on the machine: `journalctl -u aether-node -n 50`.

**The agent cannot connect.** From the root server, `nc -vz cloud.example.com 7420` must succeed. If not, look at the firewall of the controller and at the address in
`nodes.advertise`. A web server or Cloudflare must not be in between: this is not HTTP.

**The enrollment token is refused.** It works once and for 24 hours. `aether root enroll NAME` prints a new one.

**"The controller's key … does not match the pinned fingerprint".** The agent reached something else than the controller it was enrolled with: a wrong address, a program that intercepts TLS, or a controller that was
installed anew without its [backup](INSTALLATION.md#backup-and-recovery). In the last case, enroll the node again.

**The root is "degraded" again and again.** Heartbeats arrive late. Usually the machine has too little memory or processor left, or the network loses packets.

## Servers do not start

`aether server info NAME` shows the reason, `aether server logs NAME` the console, and *Crashes* in the dashboard the end of the console of earlier attempts.

| Message | What to do |
| --- | --- |
| No root fits: … | The text says for every root what is missing: memory, processor, disk, or a rule of the placement. Add a root, lower `resources`, or change `placement` |
| Accept the Minecraft EULA … | Read it, then `aether settings --accept-eula` |
| Java … or newer is required but this root only has … | Install the release that is named, or set `java-homes`. Minecraft 26.1 and newer needs Java 25 |
| There is no stable build of … | PaperMC has not published one for this version yet. Wait, or set `software.allow-experimental` |
| A message about `fill.papermc.io`, `api.purpurmc.org` or a download | The root server cannot reach PaperMC or PurpurMC. Allow HTTPS to `fill.papermc.io`, `fill-data.papermc.io`, `api.purpurmc.org` and `piston-data.mojang.com`, or use `software.local-directory` |
| The server was not ready within … seconds | The server is slow, for example because it creates a world, or it waits for something. Read the console; raise `startup-timeout-seconds` |
| Port … is used by another program | Something else on the machine uses it. The next attempt takes another port if the range has more than one |
| gave up after … crashes | Read the console and correct the cause, then `aether server restart NAME` |

**It ends without a message.** The kernel may have ended it for lack of memory: `journalctl -k | grep -i oom`. `resources.ram-limit` must leave room besides the heap; the default does so for most servers, but
some plugins need much memory outside of the heap.

## Players

**"There is no server available right now".** No group with `routing.initial: true` has a running server with room, and none is in reach of the proxy. `/cloud` on the proxy shows what it knows.

**Players cannot join at all.** Is the port of the proxy open? `aether proxy list` shows its root and port. Players enter the public address of that root, and the port unless it is 25565 or there is an SRV record.

**Players reach the proxy but no server on another root.** The proxies cannot reach the ports of that root. Check the [addresses](NODE.md#addresses-and-limits) and that its firewall allows 30000 to 30999 from the machine with the proxy.

**"Unable to verify player details" or "This server requires you to connect with Velocity".** The player joined a server directly instead of a proxy, or a template replaces `config/paper-global.yml` after the start. AETHER
writes the forwarding settings at every start; the file in the template may contain other settings.

**A stopped proxy still gets players.** Their computers remember the old DNS answer until its time to live is over. See [CLOUDFLARE.md](CLOUDFLARE.md#troubleshooting).

## Templates

**A change does not appear.** Uploading creates a version, and servers use it from their next start. `aether template deploy NAME` restarts them one after the other. With the storage `NODE_LOCAL`, the files must be changed on every root.

**A placeholder is still there as `${name}`.** No variable has this name, the file has an ending that is not [searched](CONFIGURATION.md#templates), or it is larger than 1 MiB.

**A persistent server lost a change in a file.** A new version of the template replaced the file. The old one is in `.aether/backups` in the directory of the server. Keep files that differ between servers out of templates.

## Backups

**"The node … is too old for backups".** Upgrade the agent on this root to the version of the controller.

**"The backups directory … does not exist; is its disk mounted?"** The directory from `node.yml` is missing. Mount it, or create it if it is new.

**"Read-only file system" or "AccessDeniedException".** The service may only write to its own directory. [Allow the other one](NODE.md#keep-backups-on-another-machine), and check that it belongs to `aether-node`.

**"The archive is missing on the node".** Somebody deleted or moved the file, or the directory was changed. If it returns, the backup is `READY` again after the next connect of the node.

**"The server did not confirm that it saved its worlds".** It did not answer `save-all flush` within three minutes, because it hangs or a plugin replaces the command. The backup exists, but may lack the last changes.

**"The backup lies on root …".** Nodes can only read their own directory. Restore to a server on that root, or [share the directory](NODE.md#keep-backups-on-another-machine).

## Asking for help

Open an [issue](https://github.com/Shvquu/aethercloud/issues) with what you did, what happened, the version, the output of `aether diagnostics` and the lines of the log around it. For errors of the API, add the
`requestId` of the answer: the log of the controller contains it. Remove passwords, tokens and addresses first.
