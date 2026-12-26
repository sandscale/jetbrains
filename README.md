# Sandscale for JetBrains IDEs

The Sandscale plugin for every IDE on the IntelliJ Platform, 2025.2 (build 252) and later:
IntelliJ IDEA, PyCharm, GoLand, WebStorm, PhpStorm, RubyMine, CLion, Rider, RustRover and
Android Studio. Plugin id `dev.sandscale.jetbrains`. Licensed under Apache-2.0.

It does five things:

- **Sign in** with the browser (OAuth authorization code with PKCE on a loopback port) or with a
  sign-in code (device authorization grant). The session is kept in the IDE's password storage;
  sign out revokes it at Sandscale.
- **Sandscale tool window**: sandboxes (pause, resume, fork, snapshot, stop, new; runs and their
  output, files, ports, preview links), workspaces (start, stop, open in JetBrains Gateway),
  workstations (wake, sleep, stop) and build host leases (renew, release). An account line shows
  the plan, vCPU-hours left and running boxes.
- **Run in Sandscale**: a run configuration that runs a command in a fresh sandbox with this
  project's files (cloned from your connected repository, or uploaded as a tar without secret-like
  files such as `.env` and private keys) and streams the output to the Run console.
- **Open in JetBrains Gateway**: open a workspace over SSH with a short-lived certificate.
- **Connect your AI assistant** (JetBrains AI Assistant, Junie) to the Sandscale MCP server.

The plugin decides nothing: every action it enables comes from a field the server sent, and every
refusal is shown in the server's words with its request ID. It sends no telemetry.

Documentation: https://sandscale.dev/docs . Privacy: https://sandscale.dev/privacy . Terms:
https://sandscale.dev/terms .

## Layout

- `core/`: Kotlin with no IntelliJ dependency, built from Maven Central only.
  - `Endpoints.kt`, `Http.kt`: hosts and the REST transport (`Authorization`, `X-Org-ID`, the
    error envelope, one refresh on 401, no redirects followed, Server-Sent Events).
  - `Auth.kt`, `SignInPage.kt`: sign-in with the Sandscale CLI's public OAuth client
    (`sandscale-cli`): loopback authorization code with PKCE S256 and state and RFC 9207 issuer
    checks, device grant with the verification page held to the issuer's domain, refresh, revoke.
    A session is bound to the issuer and API it was issued for and is never sent elsewhere.
  - `Api.kt`: the REST routes the plugin calls, each named by its Sandscale tool name.
  - `Runner.kt`, `ProjectArchive.kt`, `Repositories.kt`: Run in Sandscale.
  - `Connect.kt`: the Gateway decision from the server's connect answer, the MCP configuration.
  - `ui/`: the tool window and forms in plain Swing, drawn by the IDE in its own look.
- `plugin/`: the IntelliJ Platform glue (tool window factory, PasswordSafe token store,
  settings, run configuration type, actions, `plugin.xml`).
- `marketplace/`: the JetBrains Marketplace listing text and icon.

## Build and test

JDK 21. The Gradle wrapper fetches Gradle.

```sh
./gradlew -PcoreOnly=true :core:test      # unit, integration and view tests (no IDE download)
./gradlew :plugin:test :plugin:buildPlugin :plugin:verifyPlugin
./gradlew :plugin:runIde                  # a sandbox IDE with the plugin
```

`buildPlugin` downloads the IDE it compiles against from JetBrains; `-PlocalPlatformPath=/path/to/IDE`
uses an installed one. The zip is `plugin/build/distributions/sandscale-jetbrains-<version>.zip`.
`-PverifyRecommended=true` also runs the verifier against JetBrains' recommended IDE list.

To try the plugin against a real account in a sandbox IDE, run `runIde`, open Settings, Tools,
Sandscale, and sign in. The end-to-end test (`LiveE2ETest`) reads a token from
`SANDSCALE_E2E_TOKEN` and is skipped without one.

## Releases

Tag `vX.Y.Z` (matching the version in `build.gradle.kts` and `PLUGIN_VERSION` in `Http.kt`).
`release.yml` builds the zip, attaches it to a GitHub release and, when the repository secret
`JETBRAINS_TOKEN` is set, uploads it to the JetBrains Marketplace. It signs the zip only when
`CERTIFICATE_CHAIN`, `PRIVATE_KEY` and `PRIVATE_KEY_PASSWORD` are set.

See `CONTRIBUTING.md` and `SECURITY.md`.
