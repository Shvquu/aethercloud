# 13. One command downloads a release and runs its installers

Status: accepted, December 2026

## Context

Whoever tries AETHER should paste one line and have a running cloud. Until now it took two archives, two installers, and a token carried from one to the other.

## Decision

`curl -fsSL https://shvquu.github.io/aethercloud/install.sh | bash` runs `scripts/get.sh`. The script finds the latest release, checks the archives against `SHA256SUMS`, and runs the
installers inside them. It has no installation steps of its own, apart from joining the machine to the controller it has just installed. GitHub Pages serves it next to the libraries,
published from `main` after all tests passed. The version comes from the names in `SHA256SUMS`, because the API of GitHub limits requests without an account.

## Consequences

The script works with every release since 1.0.0, so it can be corrected without a new release, but it may only use options that those installers have. The checksums find damaged
downloads. They do not protect against someone who controls the releases on GitHub, just as with a download by hand. An installed AETHER is never upgraded by this command, so running it
twice is harmless.

## Alternatives

A domain of its own such as `get.example.com` (shorter, but it has to be paid for and kept; it can point to the same file later). The script as a file of each release (a longer address, and
a mistake in it stays until the next release). Packages for `apt` (the best way on Debian and Ubuntu, but they need a signed repository, and PostgreSQL would still need its own setup).
