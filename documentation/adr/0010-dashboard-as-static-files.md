# 10. The dashboard is a static export, served by the controller

Status: accepted, December 2026

## Context

The dashboard uses Next.js. Its server would be one more program to install, protect and upgrade.

## Decision

The build creates static files, and the controller serves them. The browser talks to the public API with a cookie that scripts cannot read. A content security policy allows only the scripts of the build, by their hashes.

## Consequences

There is one program, one port and one version. The dashboard can do nothing that the API does not offer to everyone. Rendering on a server is not available, and not needed behind a sign-in.

## Alternatives

A Node.js server next to the controller (more to operate, and it would need access to sessions).
