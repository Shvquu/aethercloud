# 2. PostgreSQL is the only source of truth, Redis is optional

Status: accepted, December 2026

## Context

State must survive crashes, and two changes at once must not overwrite each other. The specification names PostgreSQL and Redis.

## Decision

All persistent state is in PostgreSQL, with constraints and transactions for everything that must not happen twice. Redis only passes events on. AETHER works without it.

## Consequences

There is one thing to back up and one that has to be highly available. A cache cannot disagree with the database, because there is none that is trusted. Every change costs a transaction, which the load test showed to be no limit at 1,500 servers.

## Alternatives

State in Redis with PostgreSQL as an archive (two truths); an embedded database (no second controller).
