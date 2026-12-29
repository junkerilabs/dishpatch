# Security scanning in CI

Every pull request and every push to `main` runs these scans. A finding at or above the threshold
fails the check, and each scan keeps its full report as an artifact of the workflow run for 30
days.

| Check | Tool | Fails the build on | Report artifact |
| --- | --- | --- | --- |
| `Build and scan container image` | Trivy | A high or critical vulnerability in the image that has a fix available | `trivy-image-report` |
| `Scan history for secrets` | Gitleaks | Any secret in any commit of the history | `gitleaks-report` |
| `SonarCloud Code Analysis` | SonarCloud | The quality gate, which includes the security rating and security hotspots on new code | SonarCloud project page |

Dependencies are also watched by Dependabot (see `dependency-scanning.md`), and GitHub secret
scanning with push protection blocks a detected secret before it reaches the repository.

The Gitleaks report redacts the secret it found. A real secret is revoked first, then removed;
removing it from the code alone is not enough, because it stays in the history.

## Scanning the running staging API (ZAP)

After each deploy to staging, the deploy workflow's `Scan staging for security problems` job
(KAN-198) runs OWASP ZAP's API scan against the new staging API on the staging host, using the
commit's own `docs/api/openapi.json`. It scans twice: once signed in as the rehearsal restaurant's
owner and once as the platform operator, each with a fresh access token, so every tenant and
platform route is tried with a real session. The job fails on any high-risk alert, and production
waits for it. Its reports, `zap-owner.*` and `zap-operator.*` in HTML, JSON and Markdown, are kept
in the run's `staging-zap-reports` artifact for 30 days.

- **Turning it on:** the job runs only when the repository variable `STAGING_ZAP` is `true`. It
  needs what the staging check needs to sign in (`docs/operations/staging-check.md`): the rehearsal
  restaurant in `deploy/.rehearsal-state`, and the `STAGING_OPERATOR_EMAIL`,
  `STAGING_OPERATOR_PASSWORD` and `STAGING_OPERATOR_TOTP_KEY` secrets of the `staging` environment.
  The operator must have signed in once by hand and set up the authenticator; the job never sets
  one up. Both sign-ins send Cloudflare's dummy Turnstile response, which staging's test keys accept,
  so the scan also works with `TURNSTILE_EVERY_SIGN_IN` and `TURNSTILE_OPERATOR_SIGN_IN` on.
- **What it leaves out:** signing in and out, token refresh, password, email and authenticator
  changes (they would end or replace the scan's own session) and the Stripe webhooks (they accept
  only Stripe's signatures). `scripts/staging-zap-scan.sh` removes them from ZAP's copy of the API
  document and excludes them from the scan. Everything else, including changes to the rehearsal
  restaurant's menu and settings, is fair game: staging holds test data only.
- **How long it takes:** the active part of each scan stops after 10 minutes, which keeps the
  15-minute access token valid for the whole scan.
- **Running it by hand** on the staging host, from a checkout of the deployed commit, with the same
  variables set: `scripts/staging-zap-scan.sh scan owner zap-reports` with `ACCESS_TOKEN` set to an
  owner's token, then `scripts/staging-zap-scan.sh verdict zap-reports`.

## Accepting a finding

A finding is fixed, not hidden. When a finding cannot be fixed yet, or is a false positive, it is
accepted in the same pull request with a reason anyone can check later:

- **Trivy:** add the vulnerability id to `.trivyignore` with a comment that gives the reason, who
  accepted it and a review date. Trivy reads the file from the repository root.
- **Gitleaks:** add the finding's fingerprint from the report to `.gitleaksignore` with a comment
  that explains why it is not a secret.
- **ZAP:** add a line to `.github/zap/rules.tsv`: the alert's plugin id, `IGNORE`, the alert's
  name, then the reason, who accepted it and a review date, separated by tabs.
- **SonarCloud and DeepSource:** mark the issue in the tool with the reason, or suppress it in the
  code with a comment that gives the reason next to the suppression.

Accepted findings are reviewed when the review date passes and at each dependency upgrade.

## Keeping the scanners current

The Trivy and Gitleaks images are pinned by version and digest in `.github/workflows/ci.yml`, and
the ZAP image in `scripts/staging-zap-scan.sh`.
Dependabot does not update images that are started from a workflow step, so they are updated by
hand: check each tool's release notes about once a month, then change the version and digest
together in one pull request.
