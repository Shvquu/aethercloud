# 4. Nodes and controller recognize each other by keys, not certificates of an authority

Status: accepted, December 2026

## Context

A node must be sure to talk to the right controller, and the controller to the right node. Operators should not have to run a certificate authority.

## Decision

The controller creates a key at its first start. The enrollment token contains its fingerprint and a secret that works once. The node creates an Ed25519 key, sends the public part, and signs a challenge at every connection.

## Consequences

There are no certificates to renew and no names to match. Losing the controller's key means enrolling every node again, so it is part of each backup. A node is removed by deleting its key.

## Alternatives

Mutual TLS with a private authority (renewal and revocation for no gain here); a shared password (one stolen node would be all nodes).
