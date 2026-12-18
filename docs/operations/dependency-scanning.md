# Dependency scanning

Third-party libraries are scanned for known vulnerabilities by GitHub Dependabot.

## Settings

In **GitHub > dishpatch > Settings > Advanced Security**:

1. **Dependabot alerts:** on. GitHub reports known vulnerabilities in Maven dependencies and
   GitHub Actions.
2. **Dependabot security updates:** on. Dependabot opens a pull request that upgrades a
   vulnerable dependency to the nearest fixed version.
3. **Secret scanning** and **push protection:** on. Pushes that contain a detected secret are
   blocked.

`.github/dependabot.yml` also schedules weekly version-update pull requests for Maven, GitHub
Actions, the base images in the `Dockerfile` and the services in `docker-compose.yml` and
`deploy/compose.yaml`,
grouped so they arrive as one pull request per ecosystem. For images, only minor, patch and digest
updates are proposed; a new major version (Java, PostgreSQL, Mosquitto) is planned as its own
story. Container images are also scanned in CI (see `container-image.md`).

## Handling alerts

| Severity | Target |
| --- | --- |
| Critical | Fix or mitigate within 2 working days |
| High | Within 7 days |
| Medium and low | Next planned dependency upgrade |

A Dependabot pull request goes through the same checks as any other change. If an upgrade
breaks the build, fix the code in the same pull request rather than pinning the old version.
Dismiss an alert only when the vulnerable code path is not used, and record the reason in the
dismissal.

## Why not DeepSource dependency scanning

DeepSource can also scan dependencies, but running both would report every vulnerability
twice. Dependabot is free for public repositories and can open the fix pull request itself,
so DeepSource dependency scanning stays off.
