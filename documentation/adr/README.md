# Decision records

Why AETHER is built the way it is. A record is not changed after the fact: a new one replaces it and says so. To add one, copy the form of the
others and take the next number.

| | Decision |
| --- | --- |
| [1](0001-controller-and-node-agents.md) | Controller and node agents instead of peers |
| [2](0002-postgresql-is-the-truth.md) | PostgreSQL is the only source of truth, Redis is optional |
| [3](0003-own-protocol-over-tls.md) | A small protocol of our own between controller, node and plugins |
| [4](0004-pinned-keys-for-nodes.md) | Nodes and controller recognize each other by keys, not certificates of an authority |
| [5](0005-one-active-controller.md) | Exactly one controller is active, chosen by a database lock |
| [6](0006-servers-outlive-the-agent.md) | Servers keep running when the agent stops |
| [7](0007-virtual-threads.md) | Blocking code on virtual threads, Java 21 as the baseline |
| [8](0008-velocity-and-player-transfers.md) | Proxies are equal, and players are handed over with transfers |
| [9](0009-modules-in-the-controller.md) | Extensions are modules with a small, versioned interface |
| [10](0010-dashboard-as-static-files.md) | The dashboard is a static export, served by the controller |
| [11](0011-persistent-servers-stay.md) | Persistent servers are never replaced automatically |
| [12](0012-libraries-on-github-pages.md) | The libraries are in a Maven repository on GitHub Pages |
| [13](0013-installation-with-one-command.md) | One command downloads a release and runs its installers |
| [14](0014-main-changes-through-pull-requests.md) | The main branch changes only through pull requests with green checks |
| [15](0015-updates-on-each-machine.md) | An update is a command on each machine, not a button in the dashboard |
| [16](0016-persistence-can-be-switched.md) | Persistence can be switched while servers exist |
| [17](0017-backups-on-the-node.md) | Nodes back up persistent servers themselves, as plain archives |
| [18](0018-what-players-see-is-in-the-group.md) | What players see of a proxy is part of its group and changes without a restart |
| [19](0019-plugins-control-the-cloud-through-the-controller.md) | Plugins control the cloud through the controller, with the permissions of their group |
| [20](0020-consoles-in-screen.md) | Screen sessions show consoles, but servers do not run in them |
| [21](0021-dashboard-through-a-tunnel.md) | A command sets up `cloudflared` as a service of its own for the dashboard |
