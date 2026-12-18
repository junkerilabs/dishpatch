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

The dynamic scan of the running application (OWASP ZAP against staging) is added once staging is
deployed (KAN-197, KAN-198).

## Accepting a finding

A finding is fixed, not hidden. When a finding cannot be fixed yet, or is a false positive, it is
accepted in the same pull request with a reason anyone can check later:

- **Trivy:** add the vulnerability id to `.trivyignore` with a comment that gives the reason, who
  accepted it and a review date. Trivy reads the file from the repository root.
- **Gitleaks:** add the finding's fingerprint from the report to `.gitleaksignore` with a comment
  that explains why it is not a secret.
- **SonarCloud and DeepSource:** mark the issue in the tool with the reason, or suppress it in the
  code with a comment that gives the reason next to the suppression.

Accepted findings are reviewed when the review date passes and at each dependency upgrade.

## Keeping the scanners current

The Trivy and Gitleaks images are pinned by version and digest in `.github/workflows/ci.yml`.
Dependabot does not update images that are started from a workflow step, so they are updated by
hand: check each tool's release notes about once a month, then change the version and digest
together in one pull request.
