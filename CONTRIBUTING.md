# Contributing

Thank you for helping. Reports of bugs, ideas and changes are all welcome.

**Bugs and ideas**: open an issue. For a bug, say what you did, what happened and what you expected, and add the version (`aether version`), the output of
`aether diagnostics`, and the lines of the log around it. Remove passwords, tokens and addresses first. Report weaknesses in security
[privately](documentation/SECURITY.md#reporting-a-weakness).

**Changes**

1. For anything large, open an issue first, so that we agree on the way before you spend time.
2. Read [DEVELOPMENT.md](documentation/DEVELOPMENT.md): how to build, how to test, and the rules for the code.
3. Make a branch from `main` and keep the change to one subject.
4. Add tests, update the documentation, and add a line under *Unreleased* in [CHANGELOG.md](CHANGELOG.md) if users will notice.
5. Run `./gradlew build`. For changes of the dashboard, also `npm run e2e`; for changes of the plugins, `./gradlew compatibilityCheck`.
6. Open a pull request that says what changes for users and why. The template asks for what is needed.

**Rules for pull requests**

`main` changes only through pull requests, also for maintainers. GitHub refuses direct pushes, forced pushes and deleting the branch. A pull request can be merged when

- *Build complete* has passed: every test, every supported platform, the installation on every supported system, and the container images,
- *Known vulnerabilities in dependencies* has found none,
- *Rules for pull requests* has passed: the title begins with a capital letter, has at most 100 characters and does not say "WIP", the description says what changes, and
  no database migration that is already on `main` was changed,
- and every conversation in the review is resolved.

An approval is not required. Unfinished work is a draft.

A decision that shapes the project, such as a new dependency or a change of the protocol, gets a [decision record](documentation/adr/README.md).

Your changes are published under the [MIT License](LICENSE), like the rest of the project.

Commit messages begin with a verb and say what the commit does: "Keep worlds that a restored controller does not know".
