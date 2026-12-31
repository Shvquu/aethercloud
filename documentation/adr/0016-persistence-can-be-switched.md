# 16. Persistence can be switched while servers exist

Status: accepted, December 2026. Adds to [11](0011-persistent-servers-stay.md), which stays valid.

## Context

`persistent` could only be changed while a group had no servers. Whoever noticed later that a world has to last had to delete the servers, and with them the world. The other direction would delete worlds if it simply took effect: servers that are not persistent lose their directory when they end.

## Decision

The setting can be changed at any time. The group says what is wanted. Each server has its own flag, which says whether its node may hold files that matter, and that flag changes only after the node has done its part:

- **On**: the node marks the running server, so that its directory stays when it ends. The change is refused if a connected agent is too old to do that.
- **Off**: nothing happens until the next start of a server. Before that start, the node moves its directory to `discarded`. The change has to be confirmed if servers have files.

Until a server has followed its group, everything that protects persistent servers applies to it: it is not scaled, drained or replaced.

## Consequences

Switching never deletes a file. Only an operator does, by deleting a server or emptying `discarded`, which can take up much space. A server whose root cannot be reached waits with its start until its files are set aside.

## Alternatives

- Deleting the files after a confirmation: one click too many, and a world is gone.
- Setting the files aside at once: a server that runs would have to be stopped for it, and switching back would no longer be free of consequences.
