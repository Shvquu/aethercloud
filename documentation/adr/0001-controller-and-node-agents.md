# 1. Controller and node agents instead of peers

Status: accepted, December 2026

## Context

Servers run on many machines. Something has to decide what runs where, and something has to start processes on each machine.

## Decision

One controller decides, and an agent on each root carries it out. Agents open the connection. Users describe the wanted state, and a loop in the controller works towards it.

## Consequences

Decisions have a single place, which makes them understandable and testable. Root servers need no open port. The controller could be a single point of failure, so nothing that players need depends on it, and a second one can stand by (ADR 5).

## Alternatives

Agents that agree among themselves (a consensus protocol on game servers makes operation and debugging much harder); starting processes over SSH (no reports, no recovery, and the controller would hold keys for a shell on every machine).
