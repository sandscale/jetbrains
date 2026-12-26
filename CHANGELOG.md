# Changelog

## Unreleased

## 0.1.0

First release of the Sandscale plugin for IntelliJ Platform IDEs (2025.2, build 252, and later).

- Sign in with the browser (OAuth authorization code with PKCE) or with a sign-in code (device grant). The session is kept in the IDE's password storage; sign out revokes it at Sandscale. After a browser sign-in the browser lands on the hosted Sandscale confirmation page.
- Sandscale tool window: sandboxes, workspaces, workstations and build host leases, with the actions the server allows for each (start, stop, pause, resume, fork, snapshot, renew, release), run logs, files, ports and preview links.
- Run in Sandscale: a run configuration that runs a command in a fresh sandbox with this project's files and streams the output to the Run console.
- Open a workspace in JetBrains Gateway over SSH.
- Connect JetBrains AI Assistant or Junie to the Sandscale MCP server at https://mcp.sandscale.dev/mcp.
- No telemetry. Every limit and permission is decided by Sandscale's servers.
