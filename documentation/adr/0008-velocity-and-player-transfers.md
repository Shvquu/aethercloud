# 8. Proxies are equal, and players are handed over with transfers

Status: accepted, December 2026

## Context

Several proxies on several roots are a core requirement. A player's connection ends at one proxy and cannot be moved by DNS.

## Decision

Each proxy knows all servers and works alone. Which proxies get new players is decided outside: by DNS, a load balancer or a launcher, all of which ask the same directory. Before a planned stop, a proxy uses Minecraft's transfer packet to send players to another.

## Consequences

There is no shared state between proxies that could fail. Planned stops are almost invisible from Minecraft 1.20.5 on. When a proxy fails, its players have to join again; no design can avoid that without a TCP proxy in front.

## Alternatives

A proxy in front of the proxies (it would be the new single point of failure); promising failover through DNS (it is not true for connected players).
