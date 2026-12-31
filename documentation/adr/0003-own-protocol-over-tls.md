# 3. A small protocol of our own between controller, node and plugins

Status: accepted, December 2026

## Context

Nodes and controller exchange requests in both directions, streams of console output and reports that must not be lost. The same is needed between the agent and plugins, inside a Minecraft server where every library can conflict with those of others.

## Decision

Length-prefixed JSON messages over TLS 1.3 between machines, and over the loopback address between agent and plugin. Each message is a Java record. Both sides negotiate a version, and important reports wait for a confirmation.

## Consequences

No library is needed in plugins besides Jackson, which is relocated. Messages can be read in a log. We maintain about 600 lines that a framework would bring along, with tests for loss, duplicates and versions.

## Alternatives

gRPC (large dependencies inside Minecraft servers, and no delivery guarantees beyond a connection); a message broker (another service that must run everywhere).
