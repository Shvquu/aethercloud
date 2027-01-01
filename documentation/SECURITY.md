# Security

How AETHER protects a network, what it leaves to you, and how to report a weakness.

- [Checklist](#checklist)
- [Firewall](#firewall)
- [Accounts and permissions](#accounts-and-permissions)
- [Limits](#limits)
- [Controller and nodes](#controller-and-nodes)
- [Servers and plugins](#servers-and-plugins)
- [Secrets](#secrets)
- [Audit log](#audit-log)
- [Personal data](#personal-data)
- [Reporting a weakness](#reporting-a-weakness)

## Checklist

1. Change the first password and delete the file `initial-admin-password`.
2. Serve the dashboard [through HTTPS only](INSTALLATION.md#https), or through a [Cloudflare Tunnel](INSTALLATION.md#cloudflare-tunnel). With a tunnel, Cloudflare can read what goes through it, including passwords.
3. Set the [firewall](#firewall) on every machine.
4. Give each person an account of their own, with the smallest role that is enough, and each program its own token with few permissions,
   an expiry date and, if possible, fixed addresses.
5. Make [backups](INSTALLATION.md#backup-and-recovery) every night, and store them on another machine as carefully as passwords.
   [Persistent servers](NODE.md#backups-of-persistent-servers) have their own.
6. Install plugins only from sources you trust: a plugin can do whatever its server can do.

## Firewall

| Port | Allow |
| --- | --- |
| 7420 on the controller | The addresses of your root servers |
| 443 on the controller | People who use the dashboard. Nobody if they use a [Cloudflare Tunnel](INSTALLATION.md#cloudflare-tunnel) |
| 7400 on the controller | Nobody from outside; it listens on 127.0.0.1 |
| 5432, 6379 | Only the controllers |
| Ports of proxies | Everyone |
| Ports of servers, by default 30000 to 30999 | Only your root servers with proxies |

With `ufw` on a root server that runs servers, with proxies at 203.0.113.10 and in the network 10.0.0.0/24:

```sh
sudo ufw default deny incoming
sudo ufw allow OpenSSH
sudo ufw allow from 203.0.113.10 to any port 30000:30999 proto tcp
sudo ufw allow from 10.0.0.0/24 to any port 30000:30999 proto tcp
sudo ufw enable
```

Traffic between proxy and server is Minecraft's own protocol, which is not encrypted there. If they are in different places, connect them
with a private network or a VPN such as WireGuard, and enter those addresses as private addresses.

## Accounts and permissions

Every endpoint names the [permission](API.md#permissions) it needs, and a test makes sure that none is forgotten: what has no rule is
refused. There are four roles, and you can add more:

| Role | |
| --- | --- |
| `administrator` | Everything |
| `operator` | Runs the network, without accounts, tokens of others and modules |
| `support` | Sees servers, uses consoles, sends and kicks players |
| `viewer` | Sees everything except consoles, files and accounts |

Nobody can give an account, a role or a token more than they have themselves.

**Some permissions are as powerful as a login on the root servers**: `groups.write`, `templates.write` and `instances.files` decide which
programs run there, `instances.backups` can replace all files of a server with older ones, and `instances.console` can do everything an operator can do in the game, and more with some plugins. Give them only to people you
would trust with that.

Passwords have at least 12 characters and are stored as bcrypt hashes. A session is a random value in a cookie that scripts cannot read and
that other websites cannot use. The database contains only hashes of sessions and tokens. A changed password, a disabled account and a
revoked token take effect at once.

## Limits

| | |
| --- | --- |
| Sign-ins | 10 per minute for each address and each account name (`security.logins-per-minute`). Someone who guesses passwords can therefore slow down the sign-in of an account, but existing sessions and tokens go on |
| Requests | 600 per minute for each account, or each address without a sign-in (`security.requests-per-minute`). More are answered with 429 |
| Size of a request | 16 KiB without a sign-in, 8 MiB with one, 4 GiB for template archives |

Behind a web server, the controller sees the address of a client only if `security.trusted-proxies` contains the web server.

## Controller and nodes

- The connection uses TLS 1.3. The enrollment token contains the fingerprint of the controller's key, and the agent accepts no other.
- The token works once and for 24 hours. The agent creates a key pair and sends only the public part. From then on it proves itself with a signature.
- Deleting a root, or enrolling it again, makes its old key worthless at once.
- A node can only report about its own servers. It learns about others only what its proxies and plugins need. It cannot give orders to the controller or to other
  nodes.
- A node accepts orders only from the controller it was enrolled with, and none from one that is no longer the leader.
- Orders are fixed operations such as "start this server". There is none that runs a shell command. Console commands go to the
  input of the server, and arguments are never interpreted by a shell.
- Downloads are checked against the SHA-256 that PaperMC publishes, and templates against that of the controller. PurpurMC publishes only MD5 sums, which
  detect damage but not a determined attacker; the connection itself is HTTPS.

If a root server is taken over, the attacker has the servers there, the templates used there, and the forwarding secret of the network.
Remove the root, then [change the forwarding secret](#secrets).

## Servers and plugins

All servers of a root run as the user `aether-node`, without root rights and without the right to gain them. They are not separated from each other: a
plugin on one can read the files of the others, and the identity of the agent. Treat a root as one zone of trust. Put servers with plugins you do not
trust, or servers of other people, on roots of their own, chosen with `placement`, or run the [node container](INSTALLATION.md#docker) for them.

Every server and proxy gets a token of its own for the connection to its agent, in a file only for its user. A plugin cannot speak for another server that way.
[Messages](BRIDGE.md#messages-between-servers) can be sent by every plugin of the network.

Plugins can control the cloud as far as [`plugin-permissions`](BRIDGE.md#permissions-of-plugins) of their group allows. By default they can only see players and servers.
The controller checks each call. Because servers on a root are not separated, count with a harmful plugin having the permissions of all groups on its root. `groups.write` and
`instances.console` are as good as control over all root servers: give them only to groups whose plugins you trust, and keep those on roots of their own.

## Secrets

| Secret | Where |
| --- | --- |
| Forwarding secret, Cloudflare tokens, secrets of modules | In the database, encrypted with AES-256-GCM |
| Master key for those | `master.key` in the data directory of the controller |
| Key of the controller | `node-tls.p12` in the same place, optionally with a password (`nodes.keystore-password`) |
| Key of a node | `identity.json` in its data directory |
| Database password | `/etc/aether/database-password` |
| Key of a Cloudflare Tunnel | `/var/lib/aether-tunnel` |

All these files can be read only by the user of the service. The API never returns a secret; it says only that one is set. Logs and the
audit log contain none.

To change the forwarding secret, delete it while the controller is stopped. The controller generates a new one, and servers and proxies use it after their
next start, so restart all of them together:

```sh
sudo systemctl stop aether-controller
sudo -u postgres psql aether -c "DELETE FROM settings WHERE key = 'velocity.forwarding-secret'"
sudo systemctl start aether-controller
```

## Audit log

Every change is recorded with account or token, address, time, endpoint and result, including changes that were refused, and sign-ins. Console
commands are recorded with their text, because they change servers; so do not type passwords into a console. Commands typed on a root server with
[`aether-node screen`](NODE.md#consoles-with-screen) are not recorded; that needs root rights there. The log can be read with
`audit.read`, not changed through the API, and is kept for a year (`cluster.retention.audit-days`).

Changes by plugins are recorded with the name of their server, those by modules with the id of the module. Sending players and showing them messages is
not, because plugins do that all the time.

## Personal data

AETHER stores names, UUIDs, addresses and times of visits of players for 90 days (`cluster.retention.player-days`), and addresses of dashboard
users in the audit log. Depending on where you are, laws such as the GDPR apply; name this in your privacy policy.

## Reporting a weakness

Please do not open a public issue. Use *Security → Report a vulnerability* in the
[repository](https://github.com/Shvquu/aethercloud/security), and describe how to reproduce it. Fixes are published as a new release and named in
the [changelog](../CHANGELOG.md).

The dependencies of every release are compared with the OSV database of known vulnerabilities, on each change and once a week.
