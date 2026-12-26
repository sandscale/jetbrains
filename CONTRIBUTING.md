<!-- Copyright 2026 Sandscale, Inc. -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Contributing

Thanks for helping. Bug reports and pull requests are welcome; for anything larger than a fix,
open an issue first so we can agree on the approach.

## Ground rules

- The plugin decides nothing. Which actions are offered, what a plan allows and what is refused
  all come from Sandscale's servers; the UI shows the server's fields and the server's words.
- No secrets in the repository, in logs or in a settings file. Sign-in tokens live only in the IDE's
  PasswordSafe. A change that prints, stores or sends a token elsewhere will not be merged.
- No telemetry.
- The UI follows the IDE's own look (plain Swing components, IDE icons and colours). Do not
  introduce custom themes or colours.
- Every source file starts with the Apache-2.0 header (`Copyright 2026 Sandscale, Inc.` and the SPDX line).
  By contributing you agree your work is licensed under Apache-2.0.

## Build and test

JDK 21; the Gradle wrapper downloads Gradle.

```sh
./gradlew -PcoreOnly=true :core:test        # API client, sign-in, run logic, views: no IDE download
./gradlew :plugin:test                      # the IntelliJ Platform layer in a headless IDE
./gradlew :plugin:buildPlugin               # plugin/build/distributions/sandscale-jetbrains-<version>.zip
./gradlew :plugin:verifyPlugin              # JetBrains Plugin Verifier
./gradlew :plugin:runIde                    # a sandbox IDE with the plugin installed
```

`core` talks to a fake Sandscale server on loopback in its tests (`FakeSandscale.kt`), so no account
is needed. `LiveE2ETest` runs against a real account only when `SANDSCALE_E2E_TOKEN` is set.

## Pull requests

Keep a change focused, add or update tests, and add a line under "Unreleased" in `CHANGELOG.md`.
CI (`ci.yml`) must pass.
