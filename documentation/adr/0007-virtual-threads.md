# 7. Blocking code on virtual threads, Java 21 as the baseline

Status: accepted, December 2026

## Context

Controller and agent wait for many things at once: connections, databases, processes. Paper for Minecraft 1.21 needs Java 21, and 26.1 needs Java 25.

## Decision

Everything is compiled for Java 21 and runs on 21 or newer. Concurrency uses blocking code on virtual threads instead of reactive libraries.

## Consequences

Code reads from top to bottom, and stack traces are useful. On Java 21 a virtual thread that waits inside `synchronized` blocks its carrier; under load that stopped the controller once. Such code uses `ReentrantLock`, and all tests run with a single carrier thread, so that a mistake shows as a hanging test.

## Alternatives

Reactive code (harder to write, read and debug); Java 25 as the baseline (servers with Minecraft 1.21 would need a second Java for the plugin's sake).
