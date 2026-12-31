# 20. Screen sessions show consoles, but servers do not run in them

Status: accepted, December 2026

## Context

Administrators who are signed in to a root server want to open the console of a server with GNU Screen, as they know it from other cloud systems. Until now the input of a server was a pipe that only
the agent could write to, and that was gone when the agent restarted ([record 6](0006-servers-outlive-the-agent.md)).

## Decision

A server reads its input from a named pipe, `consoles/<id>.in`, and holds it open itself, so that the input never ends. The agent writes to it, also a new agent after a restart.

For every running server the agent opens a detached screen session with the name of the server. In it, a small script prints the console file and writes what is typed to the named pipe. The server is not a child
of the session. `aether-node screen NAME` opens the session as the right user. Screen is optional: without it, everything else works as before.

## Consequences

Whatever happens to a session, by Ctrl-C, a closed window or `screen -X quit`, the server goes on, and the agent opens a new session within a minute. Dashboard and session show the same output and can be used at the same
time. Commands reach servers after a restart of the agent without the plugin, too. A session costs a few megabytes of memory. Commands typed there are not in the audit log, because the controller does not see them.

## Alternatives

Servers that run inside of screen (Ctrl-C or the end of screen would stop them, the agent would learn neither exit code nor output directly, and screen would be required). `aether server logs --follow` alone
(needs the controller and an account). A socket of the agent that sessions connect to (consoles would be gone while the agent restarts).
