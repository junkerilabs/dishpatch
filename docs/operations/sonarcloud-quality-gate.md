# SonarCloud quality gate

SonarCloud is the merge gate for new code (see `CONTRIBUTING.md`, "Code quality tools"). CI runs
the Sonar Maven scanner after `./mvnw verify` and imports `target/site/jacoco/jacoco.xml`.
The analysis settings that live in the repository are the `sonar.*` properties in `pom.xml`.
The gate, the quality profile and pull request decoration live in SonarCloud and are set once
by a project administrator, as described here.

## Quality gate

In **SonarCloud > junkerilabs > dishpatch > Administration > Quality Gate**, use the built-in
**Sonar way** gate. Its conditions on new code match the coverage and quality story:

| Condition on new code | Required |
| --- | --- |
| Reliability rating (bugs) | A, so no new bugs |
| Security rating (vulnerabilities) | A, so no new vulnerabilities |
| Security hotspots reviewed | 100% |
| Coverage | at least 80% |
| Duplicated lines | at most 3% |
| Maintainability rating | A |

If the organization's default gate is changed later, check that it still has these conditions
before relying on it for `dishpatch`.

## Quality profile

In **Administration > Quality Profiles**, Java uses **Sonar way**. It already includes the
Spring rules (for example constructor injection, `@Transactional` on public methods, and
component scanning of the default package), so no custom profile is needed.

Test sources are left out of duplication through `sonar.cpd.exclusions` in `pom.xml`. Coverage
exclusions are in `sonar.coverage.exclusions` and must match the JaCoCo excludes in the same file.

## Pull requests

- **Administration > Pull Requests:** decoration is on for GitHub, so the gate result and new
  issues appear on each pull request.
- **GitHub ruleset:** `SonarCloud Code Analysis` is a required status check on `main` (see
  `branch-protection.md`).

## Checking the setup

Open any recent pull request. The SonarCloud check should list the conditions above. If coverage
shows 0% on a pull request with tests, the scanner did not find the JaCoCo report: confirm that
the `verify` step ran before the analysis step in CI.
