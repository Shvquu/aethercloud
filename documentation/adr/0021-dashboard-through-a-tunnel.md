# 21. A command sets up cloudflared for the dashboard

Status: accepted, December 2026

## Context

The dashboard listens only on the controller's machine. Reaching it from another computer needed SSH, or a domain, a web server and an open port. It should also work through a Cloudflare Tunnel, which needs none of them.

## Decision

`aether tunnel start` installs `cloudflared` from Cloudflare's package repository and runs it as the service `aether-tunnel`, with a user and a configuration of its own. There are three ways to an address: a random one without
an account, a name of one's own domain after a sign-in in the browser, and the token of a tunnel that was made in Cloudflare's dashboard.

The controller goes on listening only on 127.0.0.1, and trusts this address to say who a visitor is. The sign-in at Cloudflare gives the right to change a whole domain, so it is deleted when tunnel and DNS record exist.

## Consequences

A dashboard is reachable from everywhere with one command, also behind a router. Nothing changes for those who do not run it. Cloudflare sees the traffic. Other tunnels on the machine are not touched, because `cloudflared` gets its
configuration by name. The tunnel goes on during an upgrade, since a random address would change with a restart.

## Alternatives

The tunnel as part of the Cloudflare module (the controller runs without the right to install or start programs, and the dashboard would have to be reachable before one could turn it on there). A tunnel by default after the installation
(whoever installs AETHER decides whether its sign-in is on the internet). `cloudflared service install` (one service per machine, and the token is in the process list).
