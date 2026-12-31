# 19. Plugins control the cloud through the controller, with the permissions of their group

Status: accepted, December 2026.

## Context

Plugins could see servers and send the players of their own server elsewhere. To start a server, change a group or reach a player on another server, they needed the REST API: an address, a token in a file of the server, and an HTTP client. Modules could read much and change little.

## Decision

`PlayerAPI`, `ServerAPI` and `GroupAPI` are interfaces in `api-models` with everything the REST API offers for players, servers and groups. Plugins for Paper and Velocity and modules get the same three, with one implementation: each method becomes an operation with JSON arguments, which goes over the existing connections to the controller. The node says which server asks; a plugin cannot choose that.

A group says in `plugin-permissions` what plugins on its servers may do. The names are those of accounts and tokens. The default is to read players and servers, which plugins could see before. Definitions of groups are not in it, because variables often contain passwords.

Nobody, neither a person nor a plugin, can give plugins a permission they do not have themselves. Otherwise `groups.write` would include all others.

Changes of a group travel as a JSON Merge Patch of what the plugin has changed. A plugin that was built against an older version does not reset settings it does not know, and two changes at the same time do not undo each other. The REST API has the same as `PATCH`.

## Consequences

There is no token to distribute, and permissions change without a restart. All plugins of a server have the same ones, because the JVM does not separate them. Servers on one root are not separated either, so the permissions protect against mistakes and between roots, not between servers of a root.

Calls need the controller. What plugins need all the time still comes from the local copy of the node.

Operations are part of the protocol and may only be added.

## Alternatives

- The SDK inside plugins: a token for each group, a way to every server for HTTPS, and its libraries in each plugin.
- Typed messages for each operation, as elsewhere in the protocol: some 25 pairs, passed on by node and plugin without a use for the types.
- Permissions for each plugin: nothing in the JVM can say reliably which plugin calls.
