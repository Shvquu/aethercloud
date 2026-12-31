# 12. The libraries are in a Maven repository on GitHub Pages

Status: accepted, December 2026

## Context

Whoever writes a plugin should add one address and one dependency, and be done. GitHub Packages asks everyone for an account and a token, even to download public packages.

## Decision

A Maven repository is a directory of files, so GitHub Pages serves it. The branch `maven` holds the files, in a single commit that is replaced each time. The workflow *Libraries* adds a snapshot for
each tested commit on `main` and a version for each release. A published release is never replaced. GitHub Packages still receives the releases.

## Consequences

Nobody needs a token, and nothing outside of GitHub is involved. A site may have 1 GB; a version takes 2 MB, and only three builds of a snapshot stay. The address contains the name of the GitHub
account: if the project moves, builds have to change it, unless it gets a domain of its own first.

## Alternatives

GitHub Packages alone (the token). JitPack (builds the source again on machines of others, under a different group). Maven Central (the best address, but it asks for proof of the domain
`aether.cloud`, signatures and a license; possible later, with the same libraries). The branch without Pages, through `raw.githubusercontent.com` (limits requests without an account).
