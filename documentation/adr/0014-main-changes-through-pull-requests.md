# 14. The main branch changes only through pull requests with green checks

Status: accepted, December 2026

## Context

Every tested commit on `main` is published: as a snapshot of the libraries, and as the script that installs AETHER with one command. A direct push reached `main` before any test had run.

## Decision

A ruleset of GitHub, "Protect main", refuses direct pushes, forced pushes and deleting `main`. A pull request can be merged when the checks *Build complete*, *Known vulnerabilities in
dependencies* and *Rules for pull requests* have passed and all conversations are resolved. *Build complete* is one job that waits for all others of the workflow *Build*, so a new or renamed job needs no change
of the ruleset. Nobody is exempt, administrators included.

An approval is not required, because the project has one maintainer, and GitHub does not let people approve their own pull requests. A pull request does not have to contain the
newest `main` either, because each merge would then start a full build in every other one.

## Consequences

Two pull requests that pass alone can still break `main` together. The build of `main` finds that, and nothing is published from it. In an emergency, an administrator can switch the
ruleset off under *Settings > Rules > Rulesets*. Tags for releases and the branch `maven`, which a workflow writes, are not covered.

## Alternatives

An exemption for administrators (more convenient, but the rules would then not apply to the only person who merges). The older branch protection (rulesets replace it, and everyone can read them).
A merge queue (tests the combination of pull requests, but is only available to organizations).
