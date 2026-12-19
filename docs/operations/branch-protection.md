# Branch protection for `main`

`main` is always releasable. Every change reaches it through a squash-merged pull request
that passed CI and the SonarCloud quality gate.

## Required ruleset

Configure in **GitHub > dishpatch > Settings > Rules > Rulesets > New branch ruleset**.

| Setting | Value | Why |
| --- | --- | --- |
| Name | `Protect main` | |
| Enforcement status | Active | |
| Target branches | Include default branch | Follows `main` if the default branch is ever renamed |
| Bypass list | Empty | No one pushes around the checks, including admins |
| Restrict deletions | On | `main` cannot be deleted |
| Block force pushes | On | History on `main` is never rewritten |
| Require linear history | On | Matches squash-only merging |
| Require a pull request before merging | On | |
| Required approvals | 0 while there is one maintainer; 1 once a second reviewer joins | GitHub does not let authors approve their own pull requests |
| Dismiss stale approvals on new commits | On | An approval covers the code that was reviewed |
| Require conversation resolution | On | Review comments are answered before merge |
| Allowed merge methods | Squash only | One commit per change, with a Conventional Commit title |
| Require status checks to pass | On, with "Require branches to be up to date" | |
| Required checks | `Build, test and analyze`, `Build and scan container image`, `Scan history for secrets`, `SonarCloud Code Analysis`, `DeepSource: Java` and `Breaking changes` | The build, style, tests and coverage, the image build and its vulnerability scan, the secret scan of the whole history, the quality gate, DeepSource's Java analysis, and the OpenAPI breaking-change check |

`Breaking changes` comes from `.github/workflows/api-contract.yml`. It runs on every pull request,
so requiring it never blocks a pull request that leaves the API alone. A pull request that breaks
the contract on purpose carries the `api-breaking-change` label, which turns the failure into a
notice. The other DeepSource checks are not required.

`Aiven integration tests` comes from `.github/workflows/integration-db.yml`. It runs the migrations
and the integration tests against the shared Aiven PostgreSQL 18 server on every pull request and
after every merge (see `integration-database.md`). It is not required yet; add it to the list once
it has passed reliably.

## Related repository settings

- **Settings > General > Pull Requests:** only "Allow squash merging" is enabled, and
  "Automatically delete head branches" is on.
- **Settings > Advanced Security:** Dependabot alerts on (see `dependency-scanning.md`), and
  secret scanning with push protection on.

## Secrets for Dependabot pull requests

`SonarCloud Code Analysis` is a required check, so it has to run on Dependabot pull requests
too. Dependabot workflows read only the Dependabot secrets, so `SONAR_TOKEN` and
`DEEPSOURCE_DSN` are stored under both **Settings > Secrets and variables > Actions** and
**Settings > Secrets and variables > Dependabot**. See `sonarcloud-token.md` for rotation.
`DATABASE_URL`, which `Aiven integration tests` needs, is stored in both places too.

## Changing the check names

If a job name in `.github/workflows/ci.yml`, `.github/workflows/api-contract.yml` or
`.github/workflows/integration-db.yml` changes,
update the required check in the ruleset in the same pull request, or merges will be blocked waiting for a check that never runs.
