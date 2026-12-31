# 6. Servers keep running when the agent stops

Status: accepted, December 2026

## Context

Agents are upgraded and can crash. Players should not notice.

## Decision

Processes are started so that they do not end with the agent. Their identity is kept on disk, console output goes to a file, and the plugin connects to the new agent.

## Consequences

Agents can be upgraded at any time. After a restart, console commands reach a server through the plugin, because its input is gone. When the machine shuts down, the agent has to stop servers itself. In containers all processes end with the container, so there the agent stops them first.

## Alternatives

Servers as children of the agent (every upgrade would be an outage); one systemd unit for each server (needs root rights for the agent).
