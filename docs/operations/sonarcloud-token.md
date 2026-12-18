# SonarCloud token renewal

CI sends analysis to SonarCloud with the `SONAR_TOKEN` repository secret. If that token
stops working, the **SonarCloud analysis** step fails with an authorization error and the
build on `main` turns red. This page explains how to replace the token before that happens.

## Current setup

| Item | Value |
| --- | --- |
| Token type | Personal access token of the SonarCloud account that owns organization `mshrestha60` |
| Token name | `dishpatch-ci` |
| Where it is stored | GitHub > dishpatch > Settings > Secrets and variables > Actions > `SONAR_TOKEN` |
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
4. Re-run the latest workflow on `main` (**Actions > CI > latest run > Re-run all jobs**)
   and confirm the **SonarCloud analysis** step passes.
5. Back in SonarCloud, select **Revoke** on the old token.

Never paste the token anywhere except the GitHub secret.

## When the build fails with an authorization error

The token expired, was revoked, or the secret was changed. Follow the rotation steps above.

## Longer-term option

SonarCloud recommends Scoped Organization Tokens for CI. They belong to the organization
instead of a person, so they keep working if the owner's account changes. Check whether the
current SonarCloud plan offers them before switching.
