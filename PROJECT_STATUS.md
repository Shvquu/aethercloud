# Project status

Last update: 1 January 2027. Released: [1.1.0](https://github.com/Shvquu/aethercloud/releases/tag/v1.1.0). In development: 1.2.0-SNAPSHOT.

## Completed milestones

| | |
| --- | --- |
| 1 Foundation | Build, shared libraries, configuration, protocol, database |
| 2 Controller and node | Enrollment, encrypted connection, processes, reconnect, leader election |
| 3 Server management | Groups, templates, scheduling, scaling, recovery |
| 4 API and command line | REST, WebSocket, Java SDK, CLI |
| 5 Minecraft | AETHER-Bridge for Paper, AETHER-Proxy for Velocity |
| 6 Dashboard | All areas, dark and light, on phones |
| 7 Cloudflare | DNS policies with dry run and protection of other records, Spectrum |
| 8 Advanced features | Several proxies with player transfer, proxy strategies, modules, alerts, diagnostics |

## Current milestone

**9 Production readiness.** Installers, containers, backups, security review, load test, documentation, automated checks and the first release are done. What is left is listed
under *Next development tasks*.

## Implemented features

| Area | |
| --- | --- |
| Roots | Any number, joined with a token that works once; limits, tags, regions, root groups; maintenance, drain, disable |
| Servers | Paper, Purpur and own jars; dynamic and persistent, and a group can change between both; backups with schedule and restore; console in the dashboard and with screen, files, crash reports, metrics |
| Proxies | Velocity groups on several roots, routing, fallback, forced hosts, tab list, server list, maintenance of the network and of server groups, own messages, transfer before a planned stop, directory for load balancers |
| Scaling and recovery | By players and processor, cooldown, manual override; restart after crashes; replacement when a root fails |
| Templates | Versions, inheritance, placeholders, rolling update with automatic return, central, local or from HTTPS |
| Access | Roles, permissions, tokens with scopes, expiry and fixed addresses, limits, audit log |
| Clients | Dashboard, CLI with JSON output and completion, SDK, WebSocket events, Prometheus |
| Extension | Controller modules, routing strategies, plugin APIs with PlayerAPI, ServerAPI and GroupAPI for the whole network and permissions for each group; libraries in a public Maven repository |
| Operation | Installers for Debian and Ubuntu, also with one command, update command with automatic return, Cloudflare Tunnel for the dashboard, backup and restore, images, standby controllers |

## Missing features

- Backups of persistent servers are full copies in a directory of the node; there is no upload to S3 or similar storage. Moving a server to another root takes [some steps by hand](documentation/INSTALLATION.md#backup-and-recovery).
- Servers on one root are not separated from each other by the system, see [SECURITY.md](documentation/SECURITY.md#servers-and-plugins). `cpu-limit` is what Java is told, not a hard limit.
- Folia runs only as a server jar of your own; there is no type for it.
- Modules are loaded when the controller starts; there is no installation through the dashboard.

## Known bugs

None at the moment.

## Test status

| | |
| --- | --- |
| Unit, integration and end-to-end tests | pass |
| Plugins against the APIs of Paper 1.21 to 1.21.11, 26.1.2, 26.2, 26.3, and Velocity 3.4 and 4.4 | pass |
| AETHER-Bridge in real Paper servers 1.21.1, 1.21.4, 1.21.8, 1.21.11, 26.1.2, 26.2 and 26.3: start, connection, ticks per second, console | pass (31 December 2026) |
| Backup of the same seven versions while they run, and restore: the world is saved before it is copied, and is back after the restore. New, small worlds | pass (1 January 2027) |
| Player connections through real Velocity 3.4 and 4.4 | pass |
| Dashboard in Chrome with accessibility checks | pass |
| Installing, upgrading, backup and restore on Ubuntu 22.04 and 24.04, Debian 12 and 13; container images | pass |
| Releases 1.0.0 and 1.1.0: built from the tag, installed on a fresh Ubuntu 24.04, archives and images published | pass |
| Libraries used from a Gradle and a Maven project | pass |
| Dashboard through a real Cloudflare Tunnel with a random address, on Ubuntu 24.04 and Debian 13. Not tested: a tunnel with a Cloudflare account | pass |
| Known vulnerabilities in dependencies (OSV) | none in 680 packages |
| Load: 50 roots, 1,500 servers, 15,000 players, simulated | [results](documentation/CONTROLLER.md#size) |
| **Not tested yet** | Backups of real Paper servers with large worlds and players; real Purpur servers; players who move between real Paper servers; the real Cloudflare API, only an imitation of it |

## Next development tasks

1. Try the Cloudflare module with a real account and a zone for tests, first as a dry run.
2. Try a backup on a real Paper server with a large world and players; so far the worlds were new and empty.
3. After that: separation of servers on one root, a type for Folia.
