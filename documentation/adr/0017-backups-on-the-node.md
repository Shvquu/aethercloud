# 17. Nodes back up persistent servers themselves, as plain archives

Status: accepted, December 2026

## Context

The world of a persistent server exists once ([record 11](0011-persistent-servers-stay.md)), and until now its backup was the operator's task. A backup has to be possible while players are
on the server, must not fill the disk or slow the machine down for long, and has to be of use when the server, its group or the controller is gone.

## Decision

The node copies the files into a ZIP archive with a description next to it, in a directory that can lie on another disk or a network share. One backup runs at a time on each
node. The controller has the schedule, the permissions and a list, which it compares with the files whenever a node connects.

Paper and Purpur are told to stop saving and to write everything (`save-off`, `save-all flush`) before the copy, and to save again after it, whatever happens in between: a marker on the disk
makes the next agent do it if this one dies. What may still be wrong, such as a file of a plugin that kept changing, is a warning on the backup. A backup that
could not read a file, or during which the server started or stopped, fails as a whole.

A backup is restored only to a stopped server. The archive is checked and unpacked next to the old files, a backup of those is made first, and then the directories are exchanged. An interrupted
exchange is completed at the next start of the agent.

## Consequences

Backups can be read with any program and survive the loss of the controller. Each one is a full copy, so many of them need much space. In the default directory they do not protect against the loss of the machine; the
operator has to choose a directory elsewhere for that. Changes that a plugin makes during the copy may be missing or inconsistent, as with every copy of a running program.

## Alternatives

Snapshots of the file system (instant, but only with ZFS, Btrfs or LVM, and rights that the agent does not have). Incremental archives or a tool such as restic (less space, but another program to
install, and backups that only it can read). Sending archives to the controller (its disk and network would carry every world). Upload to S3 (useful, can be added behind the same list).
