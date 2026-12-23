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
| Bypass list | Organization admin, for pull requests only | The repository owner can merge a pull request that is blocked only by a broken third-party check; nobody pushes to `main` directly, and the delivery streams never use the bypass |
| Restrict deletions | On | `main` cannot be deleted |
| Block force pushes | On | History on `main` is never rewritten |
| Require linear history | On | Matches squash-only merging |
| Require a pull request before merging | On | |
| Required approvals | 0 while there is one maintainer; 1 once a second reviewer joins | GitHub does not let authors approve their own pull requests |
| Dismiss stale approvals on new commits | On | An approval covers the code that was reviewed |
| Require conversation resolution | On | Review comments are answered before merge |
| Allowed merge methods | Squash only | One commit per change, with a Conventional Commit title |
| Require status checks to pass | On, without "Require branches to be up to date" | Merging `main` into every open pull request after each merge would re-run all their checks; a pull request is updated from `main` only for a conflict or when it is stuck |
| Required checks | `Build, test and analyze`, `SonarCloud Code Analysis`, `Build and scan container image`, `Scan history for secrets`, `Breaking changes` and `Aiven integration tests` | The build, style, unit tests and coverage; the SonarCloud quality gate; the image build and its vulnerability scan; the secret scan of the whole history; the OpenAPI breaking-change check; and the migrations and integration tests against PostgreSQL 18 |
| Require merge queue | Off for now | See "Merge queue" below |

`Breaking changes` comes from `.github/workflows/api-contract.yml`. It runs on every pull request,
so requiring it never blocks a pull request that leaves the API alone. A pull request that breaks
the contract on purpose carries the `api-breaking-change` label, which turns the failure into a
notice. The job compares with the `main` commit GitHub merged the pull request into, not the
newest one, so endpoints that land on `main` meanwhile never read as removed by the pull request.
In the merge queue the job is skipped, which GitHub counts as passing: the pull request run
already compared its changes with `main`. DeepSource and CodePeel are not required checks. PR-Agent (`.github/workflows/pr-agent.yml`) is
the code review, and CodePeel's review is advisory; their comments are answered and resolved before
merge because conversation resolution is required.

## Merge queue

The merge queue is not turned on yet: it was not available while the repository belonged to a
personal account, so pull requests merge through auto-merge once their required checks pass. The
rest of this section describes the setup to use once it is turned on (squash, build concurrency 5,
merge 1 to 5 pull requests at a time, wait 5 minutes, status check timeout 60 minutes, only merge
non-failing pull requests), with `Third-party reviews` added to the required checks and
`SonarCloud Code Analysis` removed from them.

A pull request that passes its checks is added to the merge queue rather than merged directly.
The queue builds it on top of `main` and the pull requests ahead of it, on a temporary
`gh-readonly-queue/main/...` branch, and squash-merges it when the required checks pass there.
Nobody has to update a branch or re-run its checks by hand.

Every workflow that produces a required check also runs on the `merge_group` event. SonarCloud,
DeepSource and CodePeel analyse only pull requests and `main`, so they never report on a queue
commit and cannot be required checks themselves. `Third-party reviews`
(`.github/workflows/review-gate.yml`) reads the queued pull request's `SonarCloud Code Analysis`,
`DeepSource: Java` and `codepeel/premerge` results again in the queue, accepting each only from
the app that posts it. It does not run on pull requests: it is not a required check, and waiting
there held a hosted runner for up to an hour on every push. The SonarCloud and DeepSource coverage steps are
skipped in the queue.

To queue a pull request, use "Merge when ready" on the pull request, or enable auto-merge with the
squash method through the API.

`Aiven integration tests` comes from `.github/workflows/integration-db.yml`. It runs the migrations
and the integration tests against one PostgreSQL 18 database per run: a throwaway container on every
pull request and a shared hosted server (Aiven or Neon) after every merge (see
`integration-database.md`). It is required.

## Related repository settings

- **Settings > General > Pull Requests:** only "Allow squash merging" is enabled, and
  "Automatically delete head branches" is on.
- **Settings > Advanced Security:** Dependabot alerts on (see `dependency-scanning.md`), and
  secret scanning with push protection on.

## Secrets for Dependabot pull requests

`Third-party reviews` waits for `SonarCloud Code Analysis`, so SonarCloud has to run on
Dependabot pull requests too. Dependabot workflows read only the Dependabot secrets, so `SONAR_TOKEN` and
`DEEPSOURCE_DSN` are stored under both **Settings > Secrets and variables > Actions** and
**Settings > Secrets and variables > Dependabot**. See `sonarcloud-token.md` for rotation.
`DATABASE_URL`, `NEON_URL` and `SUPABASE_URL` are not needed there: `Aiven integration tests` runs
Dependabot's pull requests, like every pull request, on a throwaway container (see
`integration-database.md`). Remove them from the Dependabot secrets if they were added.

## Changing the check names

If a job name in `.github/workflows/ci.yml`, `.github/workflows/api-contract.yml` or
`.github/workflows/review-gate.yml` or `.github/workflows/integration-db.yml` changes, or a
reviewing app renames its check,
update the required check in the ruleset in the same pull request, or merges will be blocked waiting for a check that never runs.
