# Launch rehearsal

Before launch, the whole launch is rehearsed at least twice in staging, each time from an empty
environment (KAN-170, ADR 0009). `scripts/staging-rehearsal.sh` runs every step on the staging host
and times it, so a rehearsal takes minutes and its numbers go straight into the launch and rollback
runbook (KAN-171).

A rehearsal passes when every step below passes, one of the two rehearsals prints on a real cloud
printer through the staging broker, and every finding is fixed before the real launch.

## Before you start

On the staging host, once per rehearsal:

1. **The host is set up** as in [environments](environments.md#deploy-runner), with the
   [printer broker](environments.md#printer-broker) running on its certificate and port 8883 open.
   The host needs Docker Compose v2.24 or later, `curl` 7.79 or later, `openssl` and `git`.
   `qrencode`, if installed, shows the authenticator set-up as a QR code.
2. **`.env` says staging.** `DEPLOY_ENVIRONMENT=staging`, `COMPOSE_PROFILES=local-db,printing,mailpit,stripe-forward`, and mail
   sent to Mailpit as `.env.example` describes. For the printer rehearsal also
   `PRINTING_ENABLED=true` and one `MQTT_PRINTER_ACCOUNTS` pair per printer; a rehearsal without
   printers needs neither. The script refuses to delete anything unless
   `DEPLOY_ENVIRONMENT` is `staging` and `COMPOSE_PROFILES` includes both `mailpit` and `local-db`,
   so the database it resets is the container, never a managed one.
3. **Stripe is in test mode.** Test-mode keys and webhook secrets in `.env`, and the two webhook
   endpoints registered in Stripe's test mode, as [Stripe Connect](stripe-connect.md) describes.
4. **The printers** (printer rehearsal only) are on the broker: each one set to `MQTT_HOST`, port 8883 with TLS, its CPU id
   and its password ([add a printer](runbooks.md#add-a-printer), steps 1 to 3). Note each CPU id.
5. **The operator** has an authenticator app on their phone, and the email address they will use.
6. **The release.** The image digest to rehearse, its commit, and that commit's CI run, green.
7. **Pause deploys**, so a merge to main can't deploy in the middle of a rehearsal: in the runner's
   directory, `sudo ./svc.sh stop`. Start it again at the end.
8. **Copy the script** from that commit and find its newest migration:

   ```bash
   COMMIT=<commit sha>
   git -C ~/dishpatch fetch -q origin
   git -C ~/dishpatch show "$COMMIT:scripts/staging-rehearsal.sh" > /opt/dishpatch/deploy/staging-rehearsal.sh
   chmod 755 /opt/dishpatch/deploy/staging-rehearsal.sh
   git -C ~/dishpatch ls-tree --name-only "$COMMIT" src/main/resources/db/migration/ \
     | sed -n 's/.*\/V\([0-9._]*\)__.*/\1/p' | tr _ . | sort -V | tail -n 1
   ```

   `~/dishpatch` is any clone of the repository on the host.

## Run it

```bash
cd /opt/dishpatch/deploy
./staging-rehearsal.sh --yes-delete-staging-data --commit "$COMMIT" --expect-migration <newest migration> \
  all ghcr.io/junkerilabs/dishpatch@sha256:<digest> <operator email> <CPUID> [<CPUID>...]
./staging-rehearsal.sh report
```

Leave out the CPU ids to rehearse without printers. Any step can be run again on its own, for
example `./staging-rehearsal.sh smoke`; `./staging-rehearsal.sh --help` lists them. `all` stops at
the first step that fails.

The script asks for three things, at a hidden prompt where it is a secret:

- **The operator's password, twice**, in the `operator` step. The application reads it; the script
  never sees it.
- **The operator's password again and an authenticator code**, in the `location` step. On the first
  sign-in it shows the authenticator set-up link and secret, then the recovery codes, on the
  terminal only. Keep the recovery codes with the other staging secrets.
- **Stripe onboarding**: it prints a test-mode onboarding link. Open it and finish with Stripe's
  test data. The link expires; `./staging-rehearsal.sh payments` makes a new one.

Nothing secret is written to the timing record. The test owner's generated password is kept in
`.rehearsal-state`, readable only by the deploy user, so the later smoke tests can sign in; `fresh`
deletes it.

## The steps

| Step | What it does | Passes when |
|---|---|---|
| `fresh` | Stops the stack and deletes its containers, network and volumes, so staging starts empty. Needs `--yes-delete-staging-data` | No volume of `dishpatch-staging` is left |
| `deploy` | Starts the database, Mailpit and the broker, then runs `deploy.sh` with the digest: the environment is created from code | `deploy.sh` reports `Deployed`, so `/livez` and `/readyz` answered 200 |
| `migrations` | Reads Flyway's history in the database | At least one migration applied, no failed rows, and the latest version is the one given |
| `operator` | Creates the first platform operator with the `create-operator` profile ([README](../../README.md#first-platform-operator)) | The command logs `Created platform operator` |
| `location` | As the operator: signs in with the authenticator code, creates a test restaurant, invites its owner and creates a location. As the owner: reads the invitation from Mailpit, sets a generated password, signs in, sees the location, adds each printer by CPU id and prints a test page on each, then starts Stripe onboarding | Every call answers as expected and every test page's job ends `PRINTED` |
| `smoke` | `/livez` and `/readyz`; an unknown restaurant gets 404; an admin route without a token gets 401; the test restaurant's client config, location and menu answer 200; the owner signs in and lists the location | Every check prints `PASS` |
| `backup` | Takes the app out of traffic, takes the staging export from [backup and restore](backup-and-restore.md#staging-the-database-container) into `backups/`, records its row counts, and puts the app back | The export is not empty and `/readyz` answers 200 again |
| `rollback` | Takes the app out of traffic, restores the latest export over the database, compares row counts with the export's, starts the app. Needs `--yes-delete-staging-data` | Row counts match, the app is healthy, `/readyz` answers 200 and the app logs no error while it starts |
| `smoke` again | The same checks, on the restored database | Every check prints `PASS` |

### Payments

Stripe's webhooks are registered once for the platform, not per location, so the per-location step
is the owner's Stripe onboarding. The `location` step starts it and prints the link. The app does not
start without every Stripe setting in `.env`, so if Stripe refuses, the step fails: record it as a
finding, fix the Stripe values (test-mode keys, webhook secrets and the three return pages) and
restart the app, then run `./staging-rehearsal.sh payments`, which signs the test owner in again and
prints a new link. Finishing onboarding on Stripe's page stays a manual step for a person. After onboarding, check in Stripe's test-mode dashboard,
Developers, Webhooks, that both endpoints show successful deliveries for the new account.

### The printer rehearsal

At least one rehearsal passes printer CPU ids. For each printer, the `location` step shows its
status line (`"online":true` means it is signed in to the broker and sending heartbeats), sends a
test page and waits up to 120 seconds (`WAIT_SECONDS`) for the job to end. Pass: every job ends
`PRINTED` and a page comes out of every printer. The other outcomes are explained in
[testing with real printers](printer-test.md#4-print-a-test-page-on-each-printer).

### The rollback rehearsal

This is the rollback the launch allows before writes reopen (ADR 0009). `backup` takes the export
with the app stopped, as at launch while writes are closed, so the row counts are exactly the
export's. `rollback` then takes the new service out of traffic, restores the export, checks the row
counts before the app starts (rows written after the export, such as later sign-ins, are expected to
be gone), and starts the app on the restored database. It fails if the app logs an error while it
starts, so "starts clean" means no error in the log, not only `/readyz` answering. The second
`smoke` proves it serves.

### Business scenarios

The golden scenarios are JUnit tests and can't run against staging. They run in CI on the same
commit, in the `Build, test and analyze` job: the `*ScenarioTest` and `*ScenarioIT` classes (pricing,
refunds, order status, coupons, loyalty, minimum order, public menu, passwords) and the `*E2eIT`
classes, among them `PlatformOnboardingE2eIT`, the golden platform scenario. Record the link to that
commit's green CI run with each rehearsal.

## What a full rehearsal covers

Each part of KAN-170, and where it is done:

| What the launch needs | Done by | By hand |
|---|---|---|
| Start from an empty environment | `fresh` | Pause deploys first (step 7 above) and start them again afterwards |
| Create the environment from code | `deploy`: the Compose file and `deploy.sh`, with the image digest | |
| Run the Flyway migrations | `deploy` runs them as the app starts; `migrations` checks the history and the expected version | Find the newest migration of the commit (step 8 above) |
| Create the first platform operator | `operator` | Type the operator's password |
| Set up a test location | `location`: restaurant, owner invitation, location, owner sign-in | Type the operator's password and authenticator code |
| Payments for the location | `location` starts the owner's Stripe onboarding; `payments` starts it again | Finish onboarding on Stripe's page; check both webhook endpoints show deliveries |
| A printer through the staging broker | `location` with CPU ids: adds each printer, prints a test page, waits for `PRINTED` | Check a page came out of each printer |
| Smoke tests | `smoke`, twice | |
| Business scenarios | CI on the same commit (above) | Record the CI run's link |
| Rollback before writes reopen | `backup`, then `rollback`: out of traffic, restore, compare row counts, start, no error in the log | |
| Time every step | Every step and part writes `rehearsal-<date>.log`; `report` prints it | Copy the seconds into the tables below |

Still outside this page: the launch and rollback runbook itself (KAN-171), which takes the step
times from here.


## Recording the results

Every step and every part of a step adds a line to `rehearsal-<date>.log`, beside `deploys.log`:
step, start, end, seconds, outcome. `./staging-rehearsal.sh report` prints it. Copy the seconds into
the table below, and from there into the runbook (KAN-171).

| | Rehearsal 1 | Rehearsal 2 |
|---|---|---|
| Date | | |
| Image digest and commit | | |
| CI run (golden scenarios) | | |
| Printers (CPU ids) | | |

| Step | Rehearsal 1 (s) | Rehearsal 2 (s) | Notes |
|---|---|---|---|
| fresh | | | |
| deploy: supporting services | | | |
| deploy: app (deploy.sh) | | | |
| migrations | | | |
| operator | | | |
| location: operator sign-in | | | |
| location: restaurant and owner invitation | | | |
| location: location | | | |
| location: owner accepts the invitation | | | |
| location: payments | | | |
| location: printers and test pages | | | |
| smoke | | | |
| backup: out of traffic | | | |
| backup: export | | | |
| backup: back in traffic | | | |
| rollback: out of traffic | | | |
| rollback: restore | | | |
| rollback: row counts | | | |
| rollback: start and ready | | | |
| rollback: starts clean | | | |
| smoke after rollback | | | |
| all | | | |

**Findings.** Note each problem with the step, what happened and the card that fixes it. Every
finding is fixed, and the step run again, before the real launch.

### Steps run on staging on Dec 24, 2026

Not a rehearsal: staging was not emptied first and there were no printers. Several steps were run
on the live staging environment while it was set up, and they found three problems, each fixed and
merged the same day:

| Step | What happened | Fixed by |
|---|---|---|
| `operator` | The operator commands could not start: they run without the web application, and four security beans required it | KAN-324 (#285) |
| `location`, operator sign-in | The authenticator confirmation used the password step's spent token and was refused | KAN-325 (#287) |
| `location`, payments | Stripe refused the onboarding link because of an extra field | KAN-326 (#288); `payments` passed at about 20:08 UTC |

Times known from that day:

| What | Time | Source |
|---|---|---|
| `deploy: app (deploy.sh)`, app healthy after start | 24 s and 25 s | Staging deploys of `cf4e526` and `8f9ce13e` |
| Restore of the staging export (460,623 bytes) into a second database | 3.0 s for `pg_restore` | [Restore drill](backup-and-restore.md) (KAN-202) |

The timing record of the steps run that day is `rehearsal-2026-12-24.log` on the staging host
(`./staging-rehearsal.sh report` prints only today's). Its numbers are from a partial run on a
database that was not empty, so they don't fill the tables above.

## Afterwards

- Start the deploy runner again: `sudo ./svc.sh start` in its directory.
- The exports in `backups/rehearsal-*` hold the rehearsal's data; delete them once the results are
  recorded: `rm backups/rehearsal-*`.
- Leave the test restaurant in place, or start the next rehearsal with `fresh`.
