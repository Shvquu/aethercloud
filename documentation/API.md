# REST and WebSocket API

The dashboard, the command line and the SDK all use this API, so everything they can do is possible here too.

- Base address: `http://127.0.0.1:7400/api/v1` by default. Put HTTPS in front of it, see [INSTALLATION.md](INSTALLATION.md#https).
- Requests and answers are JSON in UTF-8. Times are ISO 8601 in UTC. Sizes end with their unit, such as `memoryMb` (MiB).
- `{id}` accepts an id (`srv_…`) or a name (`Lobby-1`) wherever both exist.
- For Java there is an [SDK](DEVELOPMENT.md#sdk). The examples below use `curl`.

## Sign in

Programs use an API token. Create one in the dashboard under *API Management*, or with the command line:

```console
$ aether token create backup-script --scope instances.read --scope instances.write --allow-ip 203.0.113.0/24 --expires-in-days 90
```

The token is shown once. The controller stores only its SHA-256 hash. Send it with every request:

```sh
curl -H "Authorization: Bearer $AETHER_TOKEN" http://127.0.0.1:7400/api/v1/servers
```

A token can never do more than its owner. When the owner loses a permission or is disabled, so does the token.

People sign in with `POST /auth/login`. The answer contains a session token that is used the same way. When the request has the
header `X-Aether-Client: dashboard`, the session comes as an `HttpOnly` cookie instead, and every changing request that
uses the cookie needs that header too, which protects against requests from other websites.

## Errors

Every failed request has a body like this:

```json
{"code": "NOT_FOUND", "message": "Root 'eu-9' does not exist", "details": [], "requestId": "req_01mb…"}
```

`details` lists each problem of an invalid definition. `requestId` is also in the header `X-Request-Id` and in the controller's log.
Decide by `code`; messages can change.

| Code | Status | Meaning |
|---|---|---|
| `INVALID_REQUEST` | 400 | Something in the request is wrong, see `message` and `details` |
| `UNAUTHENTICATED` | 401 | No token, or it is unknown, expired, revoked or not allowed from this address |
| `FORBIDDEN` | 403 | The token lacks the permission |
| `NOT_FOUND` | 404 | The object or address does not exist |
| `CONFLICT` | 409 | Not possible in the current state, such as a name that is in use |
| `UNSUPPORTED` | 422 | Not offered by a service AETHER uses, such as a Minecraft version without a stable Paper build |
| `RATE_LIMITED` | 429 | Too many requests, see [SECURITY.md](SECURITY.md#limits) |
| `INTERNAL` | 500 | A bug or a broken installation; the log has the details |
| `UPSTREAM_FAILED` | 502 | A service that the operation needs failed, such as Cloudflare or a download |
| `NODE_UNAVAILABLE` | 503 | The root server is not connected |
| `NOT_LEADER` | 503 | This controller is a standby. Ask another one |
| `NO_CAPACITY` | 503 | No root server fits |
| `TIMEOUT` | 504 | A node or plugin did not answer in time |

Request bodies can have up to 8 MiB, or 16 KiB before the sign-in. Template archives can have up to 4 GiB.

## Permissions

A permission is a name such as `instances.read`. `instances.*` covers all that begin with `instances.`, and `*` covers everything.
Modules add their own, below `modules.<id>.`. The third column of the tables below is the permission an endpoint needs.
*Signed in* means any account or token, and *anyone* needs no sign-in.

| Permission | Allows |
|---|---|
| `system.read`, `system.write` | See and change the settings of the cloud; diagnostics and totals |
| `roots.read`, `roots.write` | See root servers and nodes; add, change, drain and remove them, and read the agent's log |
| `groups.read`, `groups.write` | See and change server and proxy groups |
| `instances.read`, `instances.write` | See servers and proxies; create, start, stop, restart and delete them |
| `instances.console` | Read logs and send console commands |
| `instances.files` | Read and change files of a server. They include its secrets, such as the Velocity forwarding secret |
| `instances.backups` | Make, restore and delete backups of persistent servers. Restoring replaces all files of a server |
| `templates.read`, `templates.write` | See and download templates; change and roll them out |
| `players.read`, `players.write` | See players and their visits; send and kick them, and show them messages |
| `monitoring.read` | Usage, metrics and alerts |
| `modules.read`, `modules.write` | See and configure modules |
| `users.read`, `users.write` | See and change accounts and roles, and everybody's tokens |
| `tokens.write` | Create API tokens for oneself |
| `audit.read` | Read the audit log |

`groups.write`, `templates.write`, `instances.files` and `instances.console` decide what runs on the root servers. Give them only
to people you would also give a login on those machines.

Plugins on servers have permissions, too: those in [`plugin-permissions`](CONFIGURATION.md#groups) of their group. Nobody can give plugins a permission
that they do not have themselves.

## Endpoints

All paths are relative to `/api/v1`. Successful answers have status 200, or 201 for something new, 202 for something that
continues in the background, and 204 without a body.

### Accounts

| Endpoint | Does | Permission |
|---|---|---|
| `POST /auth/login` | `{username, password}` → `{token, expiresAt, identity}` | anyone |
| `POST /auth/logout` | Ends the session | signed in |
| `GET /auth/me` | `{userId, username, displayName, roles, permissions, tokenName}` | signed in |
| `POST /auth/password` | `{currentPassword, newPassword}`. Ends all other sessions of the account | signed in |
| `GET /auth/sessions` | Your sessions with `ip`, `userAgent`, `lastSeenAt`, `current` | signed in |
| `DELETE /auth/sessions/{id}` | Ends one of them | signed in |
| `GET /users` | All accounts | `users.read` |
| `POST /users` | `{username, password, displayName?, roles?, enabled?}` | `users.write` |
| `PATCH /users/{id}` | The same fields; those left out stay as they are | `users.write` |
| `DELETE /users/{id}` | Removes the account with its sessions and tokens | `users.write` |
| `GET /roles` | All roles with their permissions | `users.read` |
| `POST /roles` | `{name, description?, permissions}` | `users.write` |
| `PUT /roles/{name}` | Replaces description and permissions | `users.write` |
| `DELETE /roles/{name}` | Only when nobody has the role | `users.write` |
| `GET /permissions` | All permission names, including those of modules | signed in |
| `GET /tokens` | Your tokens; with `users.read` everybody's | signed in |
| `POST /tokens` | `{name, scopes, allowedIps?, expiresInDays?}` → with the secret in `token` | `tokens.write` |
| `DELETE /tokens/{id}` | Revokes a token of yours; with `users.write` any | signed in |
| `GET /audit` | `?actor&action&before&limit` → `{items, next}`. `action` finds parts of it, such as `servers`. Pass `next` as `before` for older entries | `audit.read` |

Nobody can hand out permissions they do not have, neither through a role nor a token nor a new account.
The built-in roles `administrator`, `operator`, `support` and `viewer` cannot be changed.

### Root servers and nodes

A root server runs one node agent, so both lists have the same entries: roots with address, limits and placement, nodes with the state of the agent.

| Endpoint | Does | Permission |
|---|---|---|
| `GET /roots` | `?group&region&tag` | `roots.read` |
| `POST /roots` | Registers a root: [RootRequest](#root). Answers with the enrollment token and the command for the machine | `roots.write` |
| `GET /roots/{id}` | One root with hardware, usage and allocation | `roots.read` |
| `PATCH /roots/{id}` | Changes the given fields | `roots.write` |
| `DELETE /roots/{id}` | Removes a root without servers; `?force=true` also one that is gone with them | `roots.write` |
| `POST /roots/{id}/enrollment` | New token, for a machine that was set up again. The old agent is refused as soon as the new one joins | `roots.write` |
| `POST /roots/{id}/maintenance` | No new servers here; `{"enabled": false}` ends it | `roots.write` |
| `POST /roots/{id}/drain` | Also moves dynamic servers away; `{"enabled": false}` ends it | `roots.write` |
| `POST /roots/{id}/disable` | Takes the root out of the placement | `roots.write` |
| `POST /roots/{id}/enable` | Back to normal | `roots.write` |
| `GET /roots/{id}/statistics` | [Metrics](#metrics), `?range=1h` | `monitoring.read` |
| `GET /roots/{id}/instances` | Servers and proxies on it | `instances.read` |
| `GET /root-groups` | Names that roots are sorted into, with their number | `roots.read` |
| `PUT /root-groups/{name}` | `{description?}` | `roots.write` |
| `DELETE /root-groups/{name}` | Roots stay | `roots.write` |
| `GET /nodes` | Agents with version, address, connection and usage | `roots.read` |
| `POST /nodes` | The same as `POST /roots` | `roots.write` |
| `GET /nodes/{id}` | Also accepts the id or name of the root | `roots.read` |
| `DELETE /nodes/{id}` | The same as `DELETE /roots/{id}` | `roots.write` |
| `GET /nodes/{id}/statistics` | The same as for the root | `monitoring.read` |
| `POST /nodes/{id}/restart` | Restarts the agent. Servers keep running | `roots.write` |
| `GET /nodes/{id}/logs` | Log of the agent, `?lines=200` (up to 5000) | `roots.write` |
| `GET /nodes/{id}/processes` | Processes the agent looks after, and whether the plugin inside is connected | `roots.read` |

### Groups

Server groups and proxy groups have the same endpoints and the same [definition](CONFIGURATION.md#groups).

| Endpoint | Does | Permission |
|---|---|---|
| `GET /groups`, `GET /proxy-groups` | All definitions | `groups.read` |
| `POST /groups`, `POST /proxy-groups` | Creates one. Only `name` and, for servers, `minecraftVersion` are required | `groups.write` |
| `GET /groups/{name}`, `GET /proxy-groups/{name}` | One definition | `groups.read` |
| `PUT /groups/{name}`, `PUT /proxy-groups/{name}` | Replaces the definition. Fields left out get their defaults. Running servers use it after their next start. If servers have files and the group is no longer `persistent`, `?setFilesAside=true` has to [confirm that](NODE.md#persistent-servers) | `groups.write` |
| `PATCH /groups/{name}`, `PATCH /proxy-groups/{name}` | Changes the settings in the body and keeps the others, also those inside of objects: `{"maxServers": 20, "variables": {"mode": "duels", "old": null}}`. `null` returns to the default ([JSON Merge Patch](https://www.rfc-editor.org/rfc/rfc7396)). `?setFilesAside=true` as above | `groups.write` |
| `DELETE /groups/{name}`, `DELETE /proxy-groups/{name}` | An empty group; with `?force=true` also its servers and their files | `groups.write` |
| `POST /groups/{name}/maintenance`, `POST /proxy-groups/{name}/maintenance` | Closes the group for players; `{"enabled": false}` opens it | `groups.write` |
| `POST /groups/{name}/scale`, `POST /proxy-groups/{name}/scale` | `{"count": 5}` sets the number, `{"count": null}` returns to automatic | `groups.write` |
| `GET /groups/{name}/instances`, `GET /proxy-groups/{name}/instances` | Its servers | `instances.read` |
| `GET /proxy-groups/{name}/endpoints` | Proxies for new players, best first: `?strategy&region&latitude&longitude`. See [VELOCITY.md](VELOCITY.md#several-proxies) | `instances.read` |

### Servers and proxies

`/servers` and `/proxies` have the same endpoints.

| Endpoint | Does | Permission |
|---|---|---|
| `GET /servers`, `GET /proxies` | `?group&root&state` | `instances.read` |
| `POST /servers`, `POST /proxies` | `{group, root?, count?, start?}`. Without `root`, the scheduler chooses | `instances.write` |
| `GET /servers/{id}`, `GET /proxies/{id}` | One [instance](#instance) | `instances.read` |
| `PATCH /servers/{id}`, `PATCH /proxies/{id}` | `{memoryMb?, ramLimitMb?, cpuLimit?, maintenance?}`. Limits only for persistent servers, from their next start | `instances.write` |
| `DELETE /servers/{id}`, `DELETE /proxies/{id}` | Stops it and removes its files | `instances.write` |
| `POST /servers/{id}/start`, `POST /proxies/{id}/start` | | `instances.write` |
| `POST /servers/{id}/stop`, `POST /proxies/{id}/stop` | `{"force": true}` ends the process at once | `instances.write` |
| `POST /servers/{id}/restart`, `POST /proxies/{id}/restart` | | `instances.write` |
| `GET /servers/{id}/logs`, `GET /proxies/{id}/logs` | `?lines=200` | `instances.console` |
| `POST /servers/{id}/command`, `POST /proxies/{id}/command` | `{"command": "say Hello"}`, one line for the console of Minecraft or Velocity, never for a shell | `instances.console` |
| `GET /servers/{id}/statistics`, `GET /proxies/{id}/statistics` | [Metrics](#metrics), `?range=1h` | `monitoring.read` |
| `GET /servers/{id}/players`, `GET /proxies/{id}/players` | Who is on it | `players.read` |
| `GET /servers/{id}/crashes`, `GET /proxies/{id}/crashes` | Reason, exit code and last log lines, `?limit=20` | `instances.read` |
| `GET /servers/{id}/files`, `GET /proxies/{id}/files` | Entries of a directory, `?path=plugins` | `instances.files` |
| `GET /servers/{id}/files/content`, `GET /proxies/{id}/files/content` | A text file up to 1 MiB, `?path=server.properties` → `{path, content, sha256}` | `instances.files` |
| `PUT /servers/{id}/files/content`, `PUT /proxies/{id}/files/content` | `{path, content, sha256}`. `sha256` is the value from reading; a file that changed since then is refused with `CONFLICT` | `instances.files` |

| `GET /servers/{id}/backups`, `GET /proxies/{id}/backups` | Its [backups](#backup), newest first | `instances.read` |
| `POST /servers/{id}/backups`, `POST /proxies/{id}/backups` | `{note?}`. Copies the files of a persistent server, which may run. The event `BackupChanged` tells the result | `instances.backups` |

Changes to files of dynamic servers are gone after their next start. Change the template instead.

### Backups

| Endpoint | Does | Permission |
|---|---|---|
| `GET /backups` | [Backups](#backup) of all persistent servers and proxies, also of deleted ones, newest first | `instances.read` |
| `GET /backups/{id}` | One [backup](#backup) | `instances.read` |
| `POST /backups/{id}/restore` | `{target?, keepCurrent?}`. Replaces the files of a stopped persistent server: `target`, or the one the backup was made of. The current files are backed up first unless `keepCurrent` is `false`. The event `BackupChanged` tells the result | `instances.backups` |
| `DELETE /backups/{id}` | Deletes the files and the entry | `instances.backups` |

### Templates

| Endpoint | Does | Permission |
|---|---|---|
| `GET /templates` | All templates with their versions | `templates.read` |
| `POST /templates` | `{name, scope?, parent?, storage?, description?, exclusions?, variables?}`, see [CONFIGURATION.md](CONFIGURATION.md#templates) | `templates.write` |
| `GET /templates/{name}` | One template | `templates.read` |
| `PATCH /templates/{name}` | Replaces everything except name, storage and versions | `templates.write` |
| `DELETE /templates/{name}` | Only when no group and no other template uses it | `templates.write` |
| `POST /templates/{name}/versions` | A zip archive as `application/zip`, `?note=`. Or, for `HTTP` templates, `{url, sha256, note?}` as JSON. The new version becomes active | `templates.write` |
| `GET /templates/{name}/versions/{version}/archive` | The zip archive | `templates.read` |
| `POST /templates/{name}/versions/{version}/activate` | Uses this version from the next start of each server | `templates.write` |
| `POST /templates/{name}/deploy` | `{version?, rollback?}`. Restarts the servers that use it one by one, and returns to the previous version if one does not start | `templates.write` |
| `GET /templates/{name}/deploy` | Progress of the last rollout | `templates.read` |

```sh
curl -H "Authorization: Bearer $AETHER_TOKEN" -H "Content-Type: application/zip" --data-binary @lobby.zip \
     "http://127.0.0.1:7400/api/v1/templates/lobby/versions?note=New+spawn"
```

### Players

`{id}` is a UUID, or the name of a player who is online.

| Endpoint | Does | Permission |
|---|---|---|
| `GET /players` | Who is online, with proxy and server | `players.read` |
| `GET /players/{id}` | One of them | `players.read` |
| `GET /players/{id}/history` | Past visits, also of players who are offline, `?limit=50` | `players.read` |
| `POST /players/{id}/send` | `{"server": "Lobby-1"}`, or `{"group": "Lobby"}` for the best server by the routing strategy of the group. Needs an AETHER proxy | `players.write` |
| `POST /players/{id}/message` | Shows a [message](#message) | `players.write` |
| `POST /players/broadcast` | `{"message": {…}}` shows a [message](#message) to everybody, with `"server": "Lobby-1"` or `"group": "Lobby"` only to those who are there → `{"players": 12}` | `players.write` |
| `POST /players/{id}/kick` | `{"reason": "…"}` | `players.write` |

### Monitoring

| Endpoint | Does | Permission |
|---|---|---|
| `GET /monitoring/metrics` | [Metrics](#metrics) of the whole cloud, `?range=1h` | `monitoring.read` |
| `GET /monitoring/alerts` | `?open=true&limit=100` | `monitoring.read` |
| `GET /monitoring/crashes` | Last crashes of all servers, `?limit=50` | `instances.read` |

### System

| Endpoint | Does | Permission |
|---|---|---|
| `GET /system/health` | 200 from the leading controller, 503 from a standby, while starting (`STARTING`) or without the database (`DOWN`) | anyone |
| `GET /system/status` | Leader, version, components, open alerts | signed in |
| `GET /system/statistics` | Totals of servers, players, processor, memory, disk and network | `system.read` |
| `GET /system/version` | Versions of controller, protocol and supported Minecraft releases | signed in |
| `GET /system/settings` | `{name, eulaAccepted, statsIntervalSeconds}` | `system.read` |
| `PUT /system/settings` | Replaces them | `system.write` |
| `GET /system/diagnostics` | Problems with a suggestion for each | `system.read` |
| `GET /system/metrics` | Current values for [Prometheus](CONTROLLER.md#prometheus) | `monitoring.read` |

### Modules

| Endpoint | Does | Permission |
|---|---|---|
| `GET /modules` | Installed modules with state and configuration. Secrets show as `********` | `modules.read` |
| `GET /modules/{id}` | One module | `modules.read` |
| `POST /modules/{id}/enable` | | `modules.write` |
| `POST /modules/{id}/disable` | | `modules.write` |
| `PUT /modules/{id}/config` | Replaces the configuration and restarts the module. A secret sent as `********` stays as it is | `modules.write` |
| `/modules/{id}/api/**` | Endpoints of the module itself, such as [those for Cloudflare](CLOUDFLARE.md) | set by the module |

## Objects

### Root

Fields for `POST /roots` and `PATCH /roots/{id}`. Only `name` is required.

```json
{
  "name": "eu-1", "description": "Falkenstein", "publicAddress": "203.0.113.10", "privateAddress": "10.0.0.10", "network": "vlan-1",
  "region": "eu-central", "latitude": 50.1, "longitude": 8.7, "tags": ["nvme"], "groups": ["EU"], "priority": 0, "state": "ENABLED",
  "limits": {"reservedMemoryMb": 1024, "memoryOvercommit": 1.0, "cpuOvercommit": 4.0, "maxInstances": 200, "portStart": 30000, "portEnd": 30999}
}
```

Answers also have `id`, `nodeId`, `hostname`, `status` (`AWAITING_ENROLLMENT`, `ONLINE`, `DEGRADED`, `UNREACHABLE`), `hardware`, `usage`,
`allocation`, `lastHeartbeat` and `createdAt`. [NODE.md](NODE.md#addresses-and-limits) explains the fields.

### Instance

```json
{
  "id": "srv_01mb…", "name": "Lobby-1", "kind": "SERVER", "group": "Lobby", "software": "PAPER", "minecraftVersion": "26.3",
  "rootId": "root_01mb…", "rootName": "eu-1", "state": "RUNNING", "desiredState": "RUNNING", "persistent": false, "maintenance": false,
  "address": "203.0.113.10", "port": 30000, "memoryMb": 2048, "ramLimitMb": 2304, "cpuLimit": 2.0,
  "stats": {"instanceId": "srv_01mb…", "cpuPercent": 31.5, "memoryMb": 1650, "heapUsedMb": 900, "heapMaxMb": 2048, "players": 12, "maxPlayers": 100,
            "tps": 20.0, "mspt": 8.4, "uptimeSeconds": 3600},
  "lastError": null, "crashes": 0, "createdAt": "2026-12-31T10:00:00Z", "startedAt": "2026-12-31T10:00:09Z", "stoppedAt": null
}
```

States: `PENDING` (waiting for a root), `PREPARING` (files and software), `STARTING`, `RUNNING`, `STOPPING`, `STOPPED`, `CRASHED`, and `LOST`
(its root is unreachable). While something waits or has failed, `lastError` says why. `cpuPercent` of an instance is 100 for one full core;
`tps` and `mspt` come from the plugin and are missing for proxies.

### Backup

```json
{
  "id": "bkp_01mb…", "state": "READY", "reason": "MANUAL", "note": "before the update", "instanceId": "srv_01mb…", "instanceName": "Survival-1",
  "kind": "SERVER", "group": "Survival", "version": "26.3", "rootId": "root_01mb…", "rootName": "eu-1", "sizeBytes": 734003200, "dataBytes": 1288490188,
  "files": 412, "warnings": [], "error": null, "createdAt": "2026-12-31T04:00:00Z", "finishedAt": "2026-12-31T04:01:12Z", "restoringTo": null,
  "restoredAt": null
}
```

States: `RUNNING`, `READY`, `FAILED`, and `RESTORING` while its files are copied to the server `restoringTo`. Reasons: `MANUAL`, `SCHEDULED`, and `BEFORE_RESTORE` for the files that another
backup has replaced. `error` says why the backup failed; on one that is `READY`, why the last attempt to restore it failed.

### Message

```json
{
  "chat": "<green>The event begins", "actionBar": "Above the hotbar",
  "title": {"title": "<gold>Event", "subtitle": "Come to spawn", "fadeInMillis": 500, "stayMillis": 3500, "fadeOutMillis": 1000}
}
```

At least one of `chat`, `actionBar` and `title` is needed. Texts use [MiniMessage](https://docs.papermc.io/adventure/minimessage/format/).

### Metrics

```json
{"subjectType": "root", "subjectId": "root_01mb…", "stepSeconds": 15, "points": [{"at": "2026-12-31T10:00:00Z", "values": {"cpu": 31.5, "players": 120}}]}
```

Values: `cpu` (percent), `memory_mb`, `heap_mb`, `disk_mb`, `rx` and `tx` (bytes per second), `players`, `tps`. Those that do not apply are left out.

`range` is a number with `m`, `h` or `d`, such as `30m`, `6h` or `7d`. Longer ranges have larger steps.

## Events

Connect a WebSocket to `/api/v1/ws` with the same `Authorization` header, then say what you want:

```json
{"type": "subscribe", "events": ["ServerStarted", "ServerCrashed"]}
```

Without `events` or with `["*"]` you get everything. You only receive events you have the permission for, checked every 30 seconds.
Other messages:

| You send | Answer |
|---|---|
| `{"type": "subscribe", "events": […]}` | `{"type": "subscribed", "events": […]}`. Replaces the previous subscription |
| `{"type": "console", "instance": "Lobby-1", "enabled": true}` | `{"type": "console", "instanceId": "srv_…", "enabled": true}`, then `ConsoleLines` events. The answer comes when the stream has begun: load the log after it, and no line is missing. At most 8 per connection; needs `instances.console` |
| `{"type": "ping"}` | `{"type": "pong"}` |
| something invalid | `{"type": "error", "message": "…"}` |

Each event has this form, with a `data` that depends on its type:

```json
{"id": "evt_01mb…", "type": "ServerStarted", "at": "2026-12-31T10:00:09Z", "permission": "instances.read", "data": {"id": "srv_01mb…", "name": "Lobby-1"}}
```

| Type | When | `data` | Permission |
|---|---|---|---|
| `NodeConnected` | An agent connected | The [root](#root) | `roots.read` |
| `NodeDisconnected` | Its connection ended | The [root](#root) | `roots.read` |
| `RootChanged` | A root was added, changed or removed | The [root](#root), or `{id, name, removed: true}` | `roots.read` |
| `ServerCreated` | A server or proxy was created | The [instance](#instance) | `instances.read` |
| `ServerStarted` | It accepts players | The [instance](#instance) | `instances.read` |
| `ServerStopped` | It has stopped | The [instance](#instance) | `instances.read` |
| `ServerCrashed` | It ended without being asked to, or did not start; `lastError` says why | The [instance](#instance) | `instances.read` |
| `ServerDeleted` | It and its files are gone | The [instance](#instance) | `instances.read` |
| `InstanceStateChanged` | Any change of `state` | The [instance](#instance) | `instances.read` |
| `ProxyStatusChanged` | Any change of a proxy's `state` | The [instance](#instance) | `instances.read` |
| `BackupChanged` | A backup began, finished or failed, or is being restored | The [backup](#backup) | `instances.backups` |
| `BackupDeleted` | A backup is gone | `{id, instanceId}` | `instances.backups` |
| `PlayerConnected` | Somebody joined the network | `{uuid, name, proxyId, proxyName, serverId, serverName, connectedAt}` | `players.read` |
| `PlayerSwitchedServer` | Somebody is on another server | The same, with the new server | `players.read` |
| `PlayerDisconnected` | Somebody left | The same, with the last server | `players.read` |
| `ResourceUsageChanged` | Every 15 seconds | The totals of `GET /system/statistics` | `monitoring.read` |
| `CloudConfigurationChanged` | Settings, a group or a template changed | `{kind, name}`, with `kind` `settings`, `group` or `template` | `system.read`, `groups.read` or `templates.read` |
| `AlertOpened` | Something needs attention | `{id, rule, severity, subjectType, subjectId, subjectName, message, openedAt, resolvedAt}` | `monitoring.read` |
| `AlertResolved` | It is fine again | The same, with `resolvedAt` | `monitoring.read` |
| `ConsoleLines` | New lines of a console you watch | `{instanceId, name, kind, lines}` | `instances.console` |
| `cloudflare.StatusChanged` | The state of a DNS or Spectrum policy changed | `{id, name, state}` | `modules.cloudflare.read` |
| `cloudflare.DnsChanged` | A DNS record was created, changed or deleted | `{policy, zone, action, type, name, value}` | `modules.cloudflare.read` |
| `cloudflare.PolicyRemoved` | A policy and its records are gone | `{id, name}` | `modules.cloudflare.read` |

Events can be missed while you are disconnected. Read the current state from the REST API after each connection, and use events for
what happens then; the SDK does this for you. A client that reads too slowly, with 2,000 events waiting, is disconnected.

With Redis configured, the leading controller also publishes each event on the channel `aether:events`, as `{"origin": "controller-1", "event": {…}}`.

## Compatibility

Within `v1`, fields, endpoints, event types and enum values can be added, and nothing is removed or changes its meaning.
Ignore fields and events you do not know. A change that would break clients gets a new version next to `v1`.
