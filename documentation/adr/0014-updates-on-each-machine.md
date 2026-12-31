# 14. An update is a command on each machine

Status: accepted, December 2026

## Context

Getting a new release meant to find it on GitHub, download, check and unpack it, and run `upgrade.sh`, on every machine. One command should do all of that.

## Decision

`sudo aether update` and `sudo aether-node update` run `update.sh`, which is part of each release. It finds the newest release, downloads the archives for what is installed on this machine, compares them
with `SHA256SUMS`, and runs `upgrade.sh` of the new release. So backup, health check and the return to the old release stay in one place, and each release knows itself how to replace the one before.
All archives are there and checked before anything changes.

## Consequences

Someone who may use `sudo` on a machine decides when it changes, and has to do it on each machine. The checksums come from the same place as the archives: they protect against damaged downloads, and
HTTPS and the GitHub account protect against wrong ones. Pre-releases are installed only when they are named.

## Alternatives

An update of all root servers from the dashboard (controller and agents run without root rights on purpose; whoever takes over the controller would get root on every machine). Automatic updates at night
(a cloud should change when its operator is there; those who want it can put the command into cron). A package repository for apt (signing keys and a server to look after; possible later).
