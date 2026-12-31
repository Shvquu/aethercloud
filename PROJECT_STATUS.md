# Project status

Last update: 31 December 2026. Version: 0.1.0-SNAPSHOT, before the first release.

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

**9 Production readiness.** Installers, containers, backups, security review, load test, documentation, automated checks and the release workflow are done. What is left is listed
under *Next development tasks*.

## Implemented features

| Area | |
| --- | --- |
| Roots | Any number, joined with a token that works once; limits, tags, regions, root groups; maintenance, drain, disable |
| Servers | Paper, Purpur and own jars; dynamic and persistent; console, files, crash reports, metrics |
| Proxies | Velocity groups on several roots, routing, fallback, forced hosts, transfer before a planned stop, directory for load balancers |
| Scaling and recovery | By players and processor, cooldown, manual override; restart after crashes; replacement when a root fails |
| Templates | Versions, inheritance, placeholders, rolling update with automatic return, central, local or from HTTPS |
| Access | Roles, permissions, tokens with scopes, expiry and fixed addresses, limits, audit log |
| Clients | Dashboard, CLI with JSON output and completion, SDK, WebSocket events, Prometheus |
| Extension | Controller modules, routing strategies, plugin APIs; libraries in a public Maven repository |
| Operation | Installers for Debian and Ubuntu, upgrade with automatic return, backup and restore, images, standby controllers |

## Missing features

- Files of persistent servers are not backed up by AETHER, and not moved to other roots. [INSTALLATION.md](documentation/INSTALLATION.md#backup-and-recovery) describes both by hand.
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
| Player connections through real Velocity 3.4 and 4.4 | pass |
| Dashboard in Chrome with accessibility checks | pass |
| Installing, upgrading, backup and restore on Ubuntu 22.04 and 24.04, Debian 12 and 13; container images | pass |
| Libraries used from a Gradle and a Maven project | pass |
| Known vulnerabilities in dependencies (OSV) | none in 680 packages |
| Load: 50 roots, 1,500 servers, 15,000 players, simulated | [results](documentation/CONTROLLER.md#size) |
| **Not tested yet** | Real Paper servers (the workflow *Real Paper servers* is ready, but the person who starts it has to accept the Minecraft EULA); the real Cloudflare API, only an imitation of it |

## Next development tasks

1. Choose *GitHub Actions* under *Settings > Pages* and run the workflow *Libraries*, which puts the Maven repository online.
2. Start the workflow *Real Paper servers* and correct what it finds.
3. Try the Cloudflare module with a real account and a zone for tests, first as a dry run.
4. Choose a license. Without one, nobody else may use or change the code.
5. Publish `v0.1.0` by pushing the tag, see [DEVELOPMENT.md](documentation/DEVELOPMENT.md#releases).
6. After that: backups of persistent servers, separation of servers on one root, a type for Folia.
