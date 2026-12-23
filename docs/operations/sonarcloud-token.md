# SonarCloud token renewal

CI sends analysis to SonarCloud with the `SONAR_TOKEN` repository secret: the build workflow
(`ci.yml`) for `main`, and `analysis.yml` for pull requests. `analysis.yml` starts when a pull
request's build finishes and works only from that build's compiled classes, libraries and reports,
so the token never sits in an environment where the pull request's own code runs (KAN-268). It
reads its scanner settings from `sonar-project.properties` on `main`, which must match the `sonar.*`
properties in `pom.xml` (`SonarPropertiesTest` checks this). Until the second KAN-268 change
merges, the build also still analyses pull requests itself, because a `workflow_run` workflow only
runs once it is on `main`. If that token
stops working, the **SonarCloud analysis** step fails with an authorization error and the
build on `main` turns red. This page explains how to replace the token before that happens.

GitHub keeps two separate sets of repository secrets: one for Actions and one for
Dependabot. Workflows started by Dependabot can read only the Dependabot set, so
`SONAR_TOKEN` and `DEEPSOURCE_DSN` are stored in both. Without the Dependabot copies, CI
skips SonarCloud and the coverage upload on Dependabot pull requests, and the required
`SonarCloud Code Analysis` check never reports, which blocks the merge.

## Current setup

| Item | Value |
| --- | --- |
| Token type | Personal access token of a SonarCloud account that administers organization `junkerilabs` |
| Token name | `dishpatch-ci` |
| Where it is stored | GitHub > dishpatch > Settings > Secrets and variables > **Actions** and **Dependabot** > `SONAR_TOKEN` (same value in both) |
| Expiry | No fixed date. SonarCloud keeps a token with no expiry valid for 60 days after its last use, so it stays valid while CI runs at least once every 60 days. |

If a token is created with a fixed expiry (for example 30 days), it stops working on that
date even when CI uses it every day. Prefer the no-expiry option for CI, and rotate it on
the schedule below.

## Rotation schedule

- Rotate every 90 days, and immediately if the token is ever shown outside GitHub secrets
  (pasted in chat, a ticket, a log or a screenshot).
- Add a recurring calendar reminder for the repository owner.
- If the repository goes 60 days without a CI run, rotate before the next push.

## How to rotate

1. In SonarCloud, open **My Account > Security > Access tokens**.
2. Enter a name with the date, for example `dishpatch-ci-2027-03`, choose **No expiration**,
   and select **Generate Token**. Copy the value; SonarCloud shows it only once.
3. In GitHub, open **dishpatch > Settings > Secrets and variables > Actions**, edit
   `SONAR_TOKEN`, paste the new value and save.
4. Open **Settings > Secrets and variables > Dependabot**, edit `SONAR_TOKEN`, paste the
   same value and save.
5. Re-run the latest workflow on `main` (**Actions > CI > latest run > Re-run all jobs**)
   and confirm the **SonarCloud analysis** step passes.
6. Back in SonarCloud, select **Revoke** on the old token.

Never paste the token anywhere except the two GitHub secrets.

## When the build fails with an authorization error

The token expired, was revoked, or the secret was changed. Follow the rotation steps above.
If only Dependabot pull requests are missing the SonarCloud check or the DeepSource coverage
report, the Dependabot copy of `SONAR_TOKEN` or `DEEPSOURCE_DSN` is missing or out of date.

## Longer-term option

SonarCloud recommends Scoped Organization Tokens for CI. They belong to the organization
instead of a person, so they keep working if the owner's account changes. Check whether the
current SonarCloud plan offers them before switching.
