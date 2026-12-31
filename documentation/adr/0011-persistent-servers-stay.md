# 11. Persistent servers are never replaced automatically

Status: accepted, December 2026

## Context

Some servers have data that exists once, such as a survival world. Others can be replaced at any time.

## Decision

A group is one or the other. Persistent servers keep their directory, stay on their root, are not scaled, and wait when their root fails. Files of a persistent server that the controller does not know are set aside, never deleted.

## Consequences

A failure can never turn into an empty world. In exchange, a persistent server is as available as its machine. Its files need backups, see [record 16](0016-backups-on-the-node.md).

## Alternatives

Copying worlds between roots (a copy in a running game is inconsistent and slow; shared storage would be a requirement for everyone).
