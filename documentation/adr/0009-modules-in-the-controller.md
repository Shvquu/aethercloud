# 9. Extensions are modules with a small, versioned interface

Status: accepted, December 2026

## Context

Cloudflare is optional, and others want to integrate other services. Neither should be part of the core.

## Decision

A module is a jar with a descriptor and a class loader of its own. It uses only `module-api`: configuration, storage, events, endpoints, alerts, and choices of the scheduler. Modules are loaded when the controller starts. The Cloudflare module uses the same interface as everyone else.

## Consequences

The core knows nothing about Cloudflare. The interface is proven by a real module. Modules run inside the controller with its rights, so installing one is a matter of trust, and only someone with access to the machine can do it.

## Alternatives

Separate processes (safer, but every module would need an operation of its own; the REST API already serves this case); uploading jars through the dashboard (would turn a stolen account into code on the controller).
