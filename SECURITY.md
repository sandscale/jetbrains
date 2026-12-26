<!-- Copyright 2026 Sandscale, Inc. -->
<!-- SPDX-License-Identifier: Apache-2.0 -->

# Security policy

## Reporting a vulnerability

Do not open a public issue for a suspected vulnerability. Report it privately:

- through GitHub's private vulnerability reporting on this repository (Security tab, "Report a
  vulnerability"), or
- by email to security@neuralinverse.com with the subject `[VULN]` and a short description.

Include the plugin version, the IDE and its build number, what you observed, how to reproduce it
and its impact. We acknowledge a complete report within two business days and coordinate
disclosure after a fix. Please give us a reasonable time to fix an issue before you disclose it.

## Scope

This repository is the Sandscale plugin for IntelliJ Platform IDEs. It signs in with the Sandscale
CLI's public OAuth client and keeps the session in the IDE's password storage (PasswordSafe). It
holds no secret of its own, and Sandscale's servers decide every action. Issues in the Sandscale
service itself (API, console, sandboxes) go to the same address. Never include real tokens in a
report; sign out of Sandscale in the IDE and revoke any key you pasted somewhere by mistake.

## Supported versions

The latest release receives security fixes.
