# Controller

The controller knows what the network should look like, decides what runs where, and tells the node agents. It serves the API and the
dashboard. Players never connect to it: when it is off, everything that runs keeps running, players join and change servers as before, and
crashed servers wait until it returns.

[Installation](INSTALLATION.md#controller) · [Settings](CONFIGURATION.md#controller) · [How it works](ARCHITECTURE.md#controller)

- [Everyday commands](#everyday-commands)
- [What is stored where](#what-is-stored-where)
- [Several controllers](#several-controllers)
- [Redis](#redis)
- [Alerts and diagnostics](#alerts-and-diagnostics)
- [Prometheus](#prometheus)
- [Size](#size)

## Everyday commands

```sh
systemctl status aether-controller
journalctl -u aether-controller -f
sudo systemctl restart aether-controller            # after a change of controller.yml
aether status
aether diagnostics
```

`/opt/aether/controller/bin/aether-controller --health`, run as `aether-controller`, ends with 0 when the program works, for monitoring
tools and containers. `GET /api/v1/system/health` says the same without a sign-in: 200 from the controller that leads, 503 from a standby.

| Exit code | |
| --- | --- |
| 70 | It lost the leadership and ended at once. systemd starts it again as standby |
| 78 | The configuration is wrong; the last lines of the log say what. systemd does not start it again |

**Forgotten password**: an administrator sets a new one under *Users & Permissions*. If nobody can sign in any more, delete the accounts, and the next
start creates `admin` again with a new password. API tokens end with their accounts.

```sh
sudo -u postgres psql aether -c 'DELETE FROM users'
sudo systemctl restart aether-controller
sudo cat /var/lib/aether-controller/initial-admin-password
```

## What is stored where

| | |
| --- | --- |
| PostgreSQL | Everything about the network: roots, groups, servers and their state, templates, accounts, audit log, metrics, crash reports, settings of modules |
| `/var/lib/aether-controller/master.key` | Encrypts secrets in the database, such as the forwarding secret and Cloudflare tokens. Without this file they are lost |
| `/var/lib/aether-controller/node-tls.p12` | The identity that nodes check. Without this file, every node has to be enrolled again |
| `/var/lib/aether-controller/templates` | Archives of template versions |

All of this is in a [backup](INSTALLATION.md#backup-and-recovery).

## Several controllers

One controller is enough for a network of any size, and a crash of it is not an emergency. With more than one, another takes over within
seconds. Exactly one leads at any time; the others are on standby and answer only `GET /system/health`, `/system/status` and `/system/version`.

All of them need:

- the same PostgreSQL database, which should be highly available itself, or it replaces the controller as the weakest point,
- the same data directory, for example on NFS, or copies of `master.key` and `node-tls.p12` together with a synchronized `templates`
  directory,
- the same `controller.yml`, apart from `id` and `nodes.advertise`.

Steps for a second one: install it with `--no-start`, `--database-url`, `--database-user` and `--database-password-file`, connect the data
directory, and start it. Then list both on every root server, in `/etc/aether/node.yml`:

```yaml
controllers: [controller-1.example.com:7420, controller-2.example.com:7420]
```

Agents find the one that leads. The command line takes several addresses as well (`--url https://a,https://b`). For the dashboard, let your
web server or load balancer send requests to the controller whose `/api/v1/system/health` answers with 200.

The leader holds a lock in the database. If it loses the database, it ends its own process before another can take the lock, and nodes refuse
commands of a former leader, so two controllers can never give contradicting orders. See
[ADR 5](adr/0005-one-active-controller.md).

## Redis

Redis is not needed. It is useful for two things: dashboards that are connected to a standby controller still get live events, and your own
programs can [listen to events](API.md#events) without an account. Nothing is stored in it, and the network does not notice when it fails.
It hands out every event to everyone who can read it, so give it a password and keep it off the internet.

## Alerts and diagnostics

Alerts are raised and resolved by the controller. They appear in the dashboard, in `GET /monitoring/alerts` and as [events](API.md#events).

| Rule | Severity | Raised when |
| --- | --- | --- |
| `root-unreachable` | critical | The agent of a root does not answer |
| `root-memory`, `root-cpu` | warning | More than 95 % for two minutes |
| `root-disk` | warning | More than 90 % of the disk is used |
| `backup-failed` | warning | A scheduled backup of a persistent server failed |
| `instance-failed` | critical | A server crashed too often and stays off |
| `instance-pending` | warning | A server has waited for a place for a minute |
| `instance-tps` | warning | Below 15 TPS for a minute |
| `instance-memory` | warning | More than 95 % of the heap for three minutes |

Modules add rules of their own, see [CLOUDFLARE.md](CLOUDFLARE.md#checks-and-alerts).

`aether diagnostics` looks for mistakes: agents that cannot connect or have another version, groups that do not fit on any root, missing
templates and fallback groups, a missing lobby, an EULA that was not accepted. Every finding says what to do.

## Prometheus

`GET /api/v1/system/metrics` returns current values in the Prometheus format. It needs a token with the permission `monitoring.read`:

```yaml
scrape_configs:
  - job_name: aether
    scheme: https
    metrics_path: /api/v1/system/metrics
    authorization:
      credentials_file: /etc/prometheus/aether-token
    static_configs:
      - targets: [cloud.example.com]
```

| Metric | Labels | |
| --- | --- | --- |
| `aether_players`, `aether_nodes_online`, `aether_alerts_open` | | Totals |
| `aether_root_up` | `root` | 1 while the agent is connected |
| `aether_root_cpu_percent` | `root` | |
| `aether_root_memory_used_bytes`, `aether_root_memory_allocated_bytes` | `root` | In use, and reserved by servers |
| `aether_instances` | `group`, `state` | Number of servers and proxies |
| `aether_instance_players`, `aether_instance_tps` | `instance`, `group`, `root` | |
| `aether_instance_cpu_percent` | same | 100 is one core |
| `aether_instance_memory_bytes` | same | |

## Size

Measured with the [load test](DEVELOPMENT.md#load-test): one controller with a limit of 512 MB for its heap, together with PostgreSQL and
the simulated network on the same four cores.

| 50 root servers, 1,500 servers, 15,000 players | |
| --- | --- |
| All 1,500 servers placed and running | 16 seconds after the start |
| Processor in normal operation | 0.15 cores |
| List of all servers through the API | 126 ms, 230 ms at worst for 95 % of requests |
| One server through the API | 11 ms |

The servers were simulated, so the time does not include the start of Minecraft. For more than a few hundred servers, give the controller
more memory with `AETHER_CONTROLLER_OPTS=-Xmx2g` in `/etc/aether/controller.env`, and raise `database.pool-size` to 32.
