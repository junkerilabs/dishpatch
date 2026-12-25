# Verification report

The final check before launch (KAN-173): every suite green on one release candidate, a clean
rehearsal, performance budgets met, the security review closed and the quality gates passing.
This page holds the results. It is filled in as each result arrives and finished on the release
candidate, the commit that is deployed to production.

**Release candidate: not chosen yet.** The evidence below is from `main` at `87d59976` (Dec 25, 2026),
the newest commit whose CI, deploy and staging scan had all finished when this page was updated. The release candidate is chosen once the
rows marked **Open** are done, and every row is then filled in again for that commit.

| Criterion | Result | Status |
|---|---|---|
| Unit, integration, contract, security and golden scenario suites pass in CI | All green on `87d59976` (below) | Met on `87d59976`; repeat on the release candidate |
| Reconciliation of the last rehearsal shows no unexplained differences | No rehearsal yet (KAN-170) | **Open** |
| Performance budgets met | Met on the owner's Mac at production size; not yet on a production-size Linux host (KAN-194) | **Open** |
| Security review closed | Manual review done on Dec 25 and its three High findings fixed; the owner's sign-off on the accepted risks is still to do (KAN-167) | **Open** until signed off |
| Coverage and quality gates pass | SonarCloud passed; DeepSource reports only its secrets analyzer | **Open** for DeepSource |
| Results published here | This page | Filled in on the release candidate |

Merged after `87d59976`, so not yet in the evidence below: #308 (KAN-328, KAN-330, KAN-331,
KAN-333 and KAN-334, medium findings of the security review) and #300 (KAN-289, supply-chain
checks on the image). Their CI, deploy and scan results come in with the release candidate.

Known open fix: KAN-335 (#309), a bad sort value on paged lists answers with a server error
instead of 400. It is waiting for review and has to be on the release candidate.

## 1. Test suites

On `main` at `87d59976`
([CI](https://github.com/junkerilabs/dishpatch/actions/runs/51777218003),
[integration](https://github.com/junkerilabs/dishpatch/actions/runs/51777218073),
[deploy and staging scan](https://github.com/junkerilabs/dishpatch/actions/runs/51780708711)):

| Suite | Where it runs | Result |
|---|---|---|
| Unit and integration tests (JUnit, Testcontainers PostgreSQL), API end-to-end tests (`*E2eIT`) and the authorization matrix (`AuthorizationMatrixIT`) | `Build, test and analyze` | 14,000 run, 13,991 passed, 9 skipped, 0 failed |
| Integration tests against the managed PostgreSQL used in CI | `Aiven integration tests` | Passed on the pull request of every change in it (#304 the last). The run on this commit itself was cancelled when the next merge started its own |
| Golden business scenarios ([golden scenarios](golden-scenarios.md)), including the rows that deliberately differ from legacy | `Corrected scenarios` | 19 corrected-expectation tests, 19 passed; the other scenario tests run in the suite above |
| API contract: no breaking change against `main` unless labelled | `Breaking changes` (oasdiff) on every pull request | Passed on every pull request merged to this commit |
| Secrets in the full history | `Scan history for secrets` (Gitleaks) | Passed |
| Container image | `Build and scan container image` (Trivy) | Passed |
| OWASP ZAP API scan of staging, signed in as an owner and an operator | `Scan staging for security problems` | Passed (no high-risk alert) at 12:00 UTC on Dec 25. The scan at 09:58 UTC failed: a bad sort value on paged lists answered with a server error, which KAN-335 fixes. The scan at 10:28 UTC passed |

**On the release candidate:** link its CI, integration and deploy runs here and copy the counts.

## 2. Rehearsal and reconciliation

The legacy data import is parked ([ADR 0009](../decisions/0009-fresh-start-instead-of-side-by-side.md)),
so production starts empty and there is no migrated data to reconcile
([ADR 0010](../decisions/0010-verification-strategy.md), section 3). What is reconciled is the
rehearsal itself: the `rollback` step compares the row counts of the restored database with the
export's, table by table, and fails on any difference.

**Open.** Two full rehearsals from an empty staging environment, one of them printing on a real
printer, as described in [launch rehearsal](../operations/launch-rehearsal.md) (KAN-170). The
printer rehearsal waits until printer work resumes. On the release candidate: link both
rehearsals' timing records and list every finding with the card that fixed it.

## 3. Performance budgets

The budgets are in `load-tests/src/test/resources/budgets.properties`, set from the first full runs
on Dec 24 (KAN-166, [performance](../operations/performance.md#measured-on-dec-24-2026)).

| Run | Where | Answered / failed | Throughput (floor) | Memory peak | Budgets |
|---|---|---|---|---|---|
| Busiest hour | Owner's Mac, app at 2 GB and 2 CPUs | 14,557 / 0 | 19.15 a second (17.30) | 643 MiB | Met |
| 3 times the busiest hour | Owner's Mac, app at 2 GB and 2 CPUs | 43,501 / 0 | 56.42 a second (51.91) | 724 MiB | Met |
| Busiest hour | A production-size Linux host | | | | **Open** (KAN-194) |

## 4. Security review

The [go-live security checklist](../security/go-live-checklist.md) (KAN-167) is the record.

- **Manual review:** done on Dec 25, 2026, on `main` at `013ac04`, by a reviewer who wrote none of
  the code ([go-live security review](../security/reviews/2026-12-25-go-live-review.md)). Its three
  High findings were fixed with it; each smaller finding has its own card.
- **Automated items:** met, with their evidence in CI, the staging ZAP scan included (first clean
  run Dec 24, 22:31 UTC).
- **Accepted risks:** listed in the checklist, each waiting for the owner's sign-off. This is what
  keeps the review open.

**On the release candidate:** the date of the owner's sign-off.

## 5. Quality gates

| Gate | Result on `87d59976` | Status |
|---|---|---|
| SonarCloud quality gate | Passed (a required check on `main`) | Met |
| DeepSource | The secrets analyzer passed. Its Java analyzer, configured in `.deepsource.toml`, reported nothing on `main` or on any pull request checked from Dec 24, and DeepSource is not a required check ([branch protection](../operations/branch-protection.md)) | **Open** |

DeepSource has credits again (Dec 25), so the next step is to get its Java analyzer reporting and
then decide whether it becomes a required check again, which is the owner's setting.

## Sign-off

| | Date | By |
|---|---|---|
| Release candidate (commit and image digest) | | |
| Every row above met | | |
| Go decision | | |
