# 5. Exactly one controller is active, chosen by a database lock

Status: accepted, December 2026

## Context

The specification allows several active controllers only with leader election, fencing and guarantees of consistency.

## Decision

A controller leads while it holds an advisory lock in PostgreSQL. Each leadership gets a higher epoch. Nodes refuse orders from a lower epoch. A leader that cannot confirm its lock ends its process at once. Others are on standby.

## Consequences

There is no second system for elections, and two leaders cannot give orders at the same time even when a process was paused for minutes. A change of leader takes some seconds, in which nothing is started or stopped; players do not notice. More controllers do not add performance.

## Alternatives

Sharing work between active controllers (much more complexity, while one handles far more than the largest known networks need); ZooKeeper or etcd (another cluster to operate).
