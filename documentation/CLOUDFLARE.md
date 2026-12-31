# Cloudflare

The Cloudflare module keeps DNS records, and optionally Spectrum applications, in step with your network. When a proxy can take players, it is published. When it stops, crashes, enters maintenance or loses its root, it is withdrawn. The module is optional: a network without it works the same, and nothing at Cloudflare changes until you connect an account and add a policy.

- [What it can and can't do](#what-it-can-and-cant-do)
- [Setup](#setup)
- [DNS policies](#dns-policies)
- [How AETHER protects your records](#how-aether-protects-your-records)
- [Checks and alerts](#checks-and-alerts)
- [Spectrum](#spectrum)
- [Cloudflare Tunnel](#cloudflare-tunnel)
- [Module settings](#module-settings)
- [REST API](#rest-api)
- [Troubleshooting](#troubleshooting)

## What it can and can't do

**DNS is not a load balancer.** With several address records under one name, each client picks one, and resolvers and clients remember answers. Removing a dead proxy from DNS stops *new* lookups from finding it, usually within a few minutes. Players who are connected stay where they are, and players whose computer still remembers the old answer see a timeout until it expires. Players who are on a proxy when it is stopped on purpose are handled by AETHER-Proxy, see [VELOCITY.md](VELOCITY.md).

**Cloudflare's orange cloud does not carry Minecraft.** The proxy for ordinary DNS records understands HTTP only. The module refuses to turn it on for Minecraft names and offers it for the dashboard, the API and other web services. For Minecraft traffic Cloudflare has [Spectrum](#spectrum), a separate paid product.

**Private addresses stay private.** Only the *public* address of a root is ever published. If that is an address of a private network, the proxy is left out and the policy says so, without repeating the address.

## Setup

1. The module is the file `aether-cloudflare-<version>.jar` in the controller's `modules` folder. The installer puts it there.
2. Create an API token at Cloudflare: *My Profile → API Tokens → Create Token*. It needs these permissions, limited to the zones AETHER should manage:

   | Permission | Needed for |
   | --- | --- |
   | Zone → Zone → Read | Finding the zones |
   | Zone → DNS → Edit | DNS policies |
   | Zone → Zone Settings → Edit | Spectrum applications only |

   Tokens of users and account-owned tokens both work. Global API keys are not supported, because they can't be limited.
3. In the dashboard open **Cloudflare**, turn the module on, and choose **Connect account**. The token is tried before it is stored. It is encrypted with the controller's master key and never shown again. You can connect several accounts, each with several zones.

To try the module without any risk, set `"dryRun": true` in its [settings](#module-settings) first.

## DNS policies

A policy says what a name should point to. AETHER derives the records and keeps them that way. **Cloudflare → Add policy** shows the exact changes before anything is saved.

### Follow the proxies of a group

| Type | Publishes | Use it when |
| --- | --- | --- |
| `SRV` | Host name **and port** of each proxy, plus an address record per proxy, such as `proxy-1.play.example.com` | Your proxies listen on any ports. Minecraft Java looks up `_minecraft._tcp.<name>` on its own when a player enters `<name>` without a port |
| `A`, `AAAA` | The IPv4 or IPv6 address of each proxy | Your proxies listen on 25565, one per root |

Address records can't carry a port. A proxy on another port than the policy's `port` is therefore left out with a remark, rather than sending players to the wrong place.

Which proxies are published follows the rules of the proxy group: they are running, not in maintenance, not full, and their root is online and not draining. If a group has none, its `fallbackGroups` are used. **Most proxies at once** limits the number; the best ones by the group's strategy are chosen, and they stay until they become unavailable, so that DNS does not change with every player.

### Fixed values

`A`, `AAAA`, `CNAME`, `SRV` and `TXT` records with values you enter, for the dashboard, the API or anything else. With **Check connections from outside**, the controller connects to every value once in ten seconds and withdraws those that refuse twice in a row, which gives a simple failover between fixed addresses.

### When a value becomes unavailable

- **Withdraw after** (30 seconds by default): how long an unavailable proxy stays in DNS. A proxy that restarts faster causes no change.
- **When nothing is healthy**:
  - `KEEP` (default) leaves the last records. Players see a timeout instead of an unknown host, and reach the network the moment it is back, without waiting for DNS.
  - `FALLBACK` publishes the values you choose.
  - `REMOVE` deletes the records.

### Example

```bash
curl -X POST https://cloud.example.com/api/v1/modules/cloudflare/api/records \
  -H "Authorization: Bearer $AETHER_TOKEN" -H "Content-Type: application/json" -d '{
    "zone": "example.com",
    "name": "play.example.com",
    "type": "SRV",
    "proxyGroup": "EU-Proxy",
    "maxValues": 3,
    "whenEmpty": "FALLBACK",
    "fallback": ["status.example.com:25565"]
  }'
```

The same with the command line, with the policy in a YAML or JSON file:

```bash
aether module call cloudflare POST /records play.yml
aether module call cloudflare GET /records
aether module call cloudflare GET "/changes?limit=20"
```

### Fields

| Field | Default | Meaning |
| --- | --- | --- |
| `zone` | | Name of the zone. `account` and `zoneId` are only needed if several accounts reach it |
| `name` | | Complete host name. For SRV without the service labels |
| `type` | | `A`, `AAAA`, `CNAME`, `SRV` or `TXT` |
| `purpose` | `MINECRAFT` | `MINECRAFT`, `PROXY`, `INFRASTRUCTURE`, `DASHBOARD` or `API`. The last three may use Cloudflare's HTTP proxy |
| `enabled` | `true` | `false` leaves the records as they are and stops looking after them |
| `proxyGroup` | | Proxy group to follow. Excludes `values` |
| `values` | | Fixed values: addresses, a host name, `host:port` for SRV, or texts |
| `ttl` | 60 with a proxy group, else 1 | Seconds; 1 is Cloudflare's automatic value. Zones outside of the Enterprise plan accept 60 and more |
| `proxied` | `false` | Cloudflare's HTTP proxy, only for web services |
| `port` | 25565 | A and AAAA: port that players use. 0 publishes proxies on any port |
| `maxValues` | 0 | Most proxies at once, 0 for all |
| `whenEmpty`, `fallback` | `KEEP` | See above |
| `withdrawDelaySeconds` | 30 | 0 to 3600 |
| `probe` | `false` | Also check TCP connections from the controller |
| `service`, `priority`, `weight` | `_minecraft._tcp`, 0, 0 | SRV only |
| `description` | | Up to 200 characters |

Minecraft Java uses only one of several SRV records and does not weigh them. `priority` and `weight` matter for other software.

## How AETHER protects your records

- Every record that AETHER creates carries the comment `managed-by:aether cloud=<installation> record=<policy>`. **Records without exactly this mark are never changed or deleted**, whatever a policy says. Two installations can share a zone, because each knows its own mark.
- Right before a record is changed or deleted, it is read again. If the mark is gone in the meantime, nothing happens to it.
- If a record of somebody else is in the way, the policy reports a **conflict** and creates nothing next to it. **Take over existing records** in its menu lists the records and, after your confirmation, puts AETHER's mark on them.
- New values appear before old ones go, so a name never stops resolving during a change.
- Records that somebody changes by hand are corrected with the next full comparison, by default every five minutes.
- Deleting a policy deletes its records. Choose **Leave the records at Cloudflare** to keep them without the mark.
- **Dry-run mode** calculates and shows every change and makes none.
- **Changes** lists every modification with time, person or `automatic`, old and new value, reason, and errors. The entries are kept in the database (1000 by default), and actions of people are in the audit log too.

If you restore an old backup of the database, records may belong to policies that no longer exist. **Zones** marks them as *Left behind* and lets you delete them.

## Checks and alerts

Every five minutes the module asks public DNS (Cloudflare's resolver over HTTPS) for each published record and compares the answer. Right after a change a difference counts as *Spreading*, later as *Answers differ*.

| Alert | Opened when |
| --- | --- |
| `cloudflare.dns-sync` | A policy could not be synchronized three times in a row |
| `cloudflare.dns-conflict` | Records of somebody else are in the way |
| `cloudflare.dns-empty` | A policy has nothing healthy to publish |
| `cloudflare.dns-answer` | Public DNS answers something else for longer than the TTL plus five minutes |
| `cloudflare.spectrum` | A Spectrum application has no healthy origin, a conflict, or repeated errors |

Failed calls are repeated with growing pauses of up to ten minutes. The records at Cloudflare keep working while AETHER can't reach it.

## Spectrum

With Spectrum, players connect to Cloudflare, which forwards the TCP connection to a healthy proxy. The addresses of your roots stay hidden, attacks end at Cloudflare, and a dead proxy is out of rotation within seconds, without waiting for DNS. Spectrum is a paid product. Which plans include Minecraft, and how many applications, is listed in [Cloudflare's documentation](https://developers.cloudflare.com/spectrum/protocols-per-plan/).

1. Set `"spectrum": true` in the [settings](#module-settings) of the module.
2. **Cloudflare → Spectrum → Add application**: choose the name players enter and the proxy group.
3. To see the players' real addresses, keep **Pass on the players' addresses** on, and set `haproxy-protocol = true` in the `[advanced]` section of `velocity.toml` in the proxy template. Velocity then accepts connections with this protocol only, so let your firewall admit nothing but [Cloudflare's addresses](https://www.cloudflare.com/ips/) to the proxy ports.

AETHER creates one application per policy, updates its origins, and deletes it with the policy. Applications it did not create are never touched. An application needs at least one origin, so the last ones stay while no proxy is healthy.

## Cloudflare Tunnel

A tunnel can make the dashboard and the API reachable without an open port on the controller. It is independent of this module, and it does not carry Minecraft connections of ordinary clients. Install `cloudflared` on the controller machine as [Cloudflare describes](https://developers.cloudflare.com/cloudflare-one/networks/connectors/cloudflare-tunnel/), point it to `http://127.0.0.1:7400`, and add the address of the machine that runs it to `security.trusted-proxies` of the controller, see [CONFIGURATION.md](CONFIGURATION.md). If you manage the public host name yourself, a `CNAME` policy with the target `<tunnel id>.cfargotunnel.com`, the purpose *Dashboard* and Cloudflare's HTTP proxy does it.

## Module settings

*System Settings → Modules → Cloudflare → Configure*, `aether module configure cloudflare settings.yml`, or `PUT /api/v1/modules/cloudflare/config`. All fields are optional.

| Field | Default | Meaning |
| --- | --- | --- |
| `dryRun` | `false` | Show changes, make none |
| `spectrum` | `false` | Manage Spectrum applications |
| `syncIntervalSeconds` | 300 | Pause between full comparisons (30 to 86400). Changes in the network are applied within seconds in any case |
| `healthIntervalSeconds` | 300 | Pause between checks of public DNS, 0 for none |
| `allowPrivateAddresses` | `false` | Publish addresses of private networks, for DNS that only serves an internal network |
| `changeLogSize` | 1000 | Changes to remember (10 to 100000) |
| `apiUrl` | `https://api.cloudflare.com/client/v4` | Only for tests |
| `resolverUrl` | `https://cloudflare-dns.com/dns-query` | DNS-over-HTTPS resolver with JSON answers |

The controller needs outgoing HTTPS connections to `api.cloudflare.com` and `cloudflare-dns.com`.

## REST API

All paths are below `/api/v1/modules/cloudflare/api`. The permissions are `modules.cloudflare.read`, `modules.cloudflare.write` for policies, and `modules.cloudflare.accounts` for tokens.

| Endpoint | Permission | |
| --- | --- | --- |
| `GET /` | read | Accounts, policies and applications with their state |
| `GET /accounts` | read | Accounts and their zones, never the tokens |
| `POST /accounts` | accounts | `{"name", "token"}` |
| `PUT /accounts/{id}` | accounts | Rename or replace the token |
| `DELETE /accounts/{id}` | accounts | Only when no policy uses it |
| `GET /accounts/{id}/zones/{zone}/records` | read | Every record of a zone and who looks after it |
| `DELETE /accounts/{id}/zones/{zone}/records/{record}` | write | Only records that were left behind |
| `GET /records`, `GET /records/{id}` | read | Policies with their state |
| `POST /records`, `PUT /records/{id}` | write | Save a policy and apply it |
| `DELETE /records/{id}?keep=` | write | Delete a policy, `keep=true` leaves the records |
| `POST /records/preview` | write | What saving a policy would change |
| `GET /records/{id}/plan` | read | Current differences |
| `POST /records/{id}/sync`, `POST /sync` | write | Compare now |
| `POST /records/{id}/adopt?dryRun=` | write | Take over existing records |
| `GET /changes?limit=&policy=` | read | The change log, newest first |
| `GET`, `POST /spectrum`, `PUT`, `DELETE /spectrum/{id}` | read, write | Spectrum applications |

A policy's `status.state` is `SYNCED`, `PENDING` (held back by dry-run mode), `CONFLICT`, `HOLDING` (nothing healthy), `ERROR`, `PAUSED`, `REMOVING` or `UNKNOWN`.

WebSocket events: `cloudflare.DnsChanged` `{policy, zone, action, type, name, value}`, `cloudflare.StatusChanged` `{id, name, state}` and `cloudflare.PolicyRemoved` `{id, name}`.

## Troubleshooting

| You see | Do this |
| --- | --- |
| *Cloudflare refused the API token* | Check the token's permissions, zones, IP filter and expiry at Cloudflare. Replace it under *Accounts → Change* |
| *This token can't see any zone* | Add *Zone: Read* for the zone to the token |
| A proxy *is left out: it listens on port …* | Use an SRV policy, or give the proxy group the port range 25565–25565 |
| A proxy *is left out: the public address … is a private one* | Set the root's public address under *Roots* |
| *Conflict* | Someone else's record has the same name. Take it over, delete it at Cloudflare, or use another name |
| *Answers differ* for a long time | Look for an old record with the same name in *Zones*, and check that the domain's name servers are Cloudflare's |
| Players still reach a dead proxy | Their computer remembers the old answer. A TTL of 60 seconds is the least Cloudflare offers without an Enterprise plan |
