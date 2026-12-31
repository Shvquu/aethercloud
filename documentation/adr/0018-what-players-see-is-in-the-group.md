# 18. What players see of a proxy is part of its group

Status: accepted, December 2026.

## Context

The server list, messages and the text during maintenance were in `aether-proxy.properties` or `velocity.toml` on each proxy. A change needed a new version of a template and a restart of all proxies, which moves every player. Dashboard and API could not show or change them.

## Decision

Tab list, server list, messages and what happens to players when maintenance begins are fields of the group in the controller. The controller sends them to the nodes together with the list of servers, as a snapshot and then only changes, and the plugin uses them from then on. The file stays as the default beneath, so existing templates keep working.

Server groups have their own `messages` and `kick-at-maintenance`. The text of the server group comes first, because it knows best why players cannot be there.

Players have to leave only when a whole group is in maintenance. A server that is about to be removed looks to proxies like one in maintenance, and it waits for its players to finish.

## Consequences

A proxy that starts while its controller is away uses its file until the node has the settings. Older agents do not pass the new fields on, so their proxies keep the texts of the file.

## Alternatives

- Variables of the group, such as those for hosts: flat names and strings, without a check when they are saved.
- A plugin of its own for each feature: more files on each proxy, and nothing in the dashboard.
