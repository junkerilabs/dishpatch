# Runbooks

What to do when something goes wrong in staging or production (KAN-203). Each runbook starts from
what you see, says what to check, then what to do. They link to the pages that already explain
the parts in depth rather than repeating them. No secret or credential belongs on this page or
any page it links to.

Paths and commands assume the deploy directory on the host (`/opt/dishpatch/deploy`, see
[environments](environments.md)) and `docker compose -f compose.yaml`, shortened below to `dc`.

| Runbook | Start here when |
|---|---|
| [Incident triage](#incident-triage) | anything looks wrong and the cause isn't obvious |
| [Deploy and roll back](#deploy-and-roll-back) | a release has to go out or come back |
| [Restore from backup](#restore-from-backup) | data is lost or damaged |
| [Rotate a secret](#rotate-a-secret) | a secret leaked, a person with access left, or a rotation is due |
| [Printer or broker outage](#printer-or-broker-outage) | kitchen tickets stop printing |
| [Add a printer](#add-a-printer) | a restaurant gets a new or replacement printer |
| [Stripe webhook failures and replays](#stripe-webhook-failures-and-replays) | Stripe shows failed deliveries, or a payment's outcome is missing |
| [Background task backlog](#background-task-backlog) | emails, print jobs or other side effects are late or missing |
| [Rate-limit tuning](#rate-limit-tuning) | real users get 429 answers, or abuse gets through |

DoorDash is deferred until after go-live (KAN-206), so it has no runbook yet. When alerts are set
up (KAN-169), each alert links to the runbook here that handles it.

## Incident triage

1. **Is the app up?** `dc ps` shows `app` as `healthy` when `/readyz` answers 200. From outside,
   `curl -s -o /dev/null -w '%{http_code}' https://<api-domain>/readyz`. The health endpoints are
   described in [environments](environments.md#health-checks).
   - `unhealthy` with `/livez` still 200 means the app can't reach the database: go to step 2.
   - The container restarting means the app stops at startup: `dc logs --tail 200 app` names the
     setting or migration that failed. A configuration error lists every rejected setting at once.
2. **Is the database up?** `dc ps postgres` on staging; the DigitalOcean control panel for the
   managed production cluster. In the app log, `Connection is not available, request timed out`
   means the pool of `DATABASE_POOL_MAX_SIZE` connections was used up: look for slow queries
   (`Slow query` lines, `DATABASE_SLOW_QUERY_THRESHOLD`) and for a burst of traffic.
3. **What changed?** The last deploy (`APP_IMAGE` in `.env` and the time the app container was
   created: `dc ps --format '{{.Name}} {{.CreatedAt}}'`), a settings change, a provider outage.
   A problem that started with a deploy is usually fastest fixed by rolling back.
4. **Follow one failing request.** Every response carries an `X-Request-Id`, and every log line of
   that request has the same `requestId`: `dc logs app | grep <request id>`.
5. **Errors by kind.** 5xx answers are logged as `Unexpected error` with the stack trace. 429 means
   a rate limit (see [rate-limit tuning](#rate-limit-tuning)); 503 from sign-up or sign-in can mean
   Cloudflare Turnstile is unreachable (`TURNSTILE_FAIL_OPEN` decides what happens then).
6. **Resources.** `docker stats` shows the app container against its 512 MB and half-CPU limits. A
   container killed for memory restarts with `OOMKilled` in `docker inspect`.
7. **Write it down.** Start a note with the times, what you saw and what you did; it becomes the
   incident record.

## Deploy and roll back

Deploying a new version is in [environments](environments.md#deploying-a-new-version): set
`APP_IMAGE` to the new digest and run `dc up -d`.

To roll back, set `APP_IMAGE` back to the previous digest and run `dc up -d`. This is safe only
while the release being rolled back added no migration that the previous version can't run
against. Flyway never undoes a migration, and the previous version refuses to start on a schema
history it doesn't know. So before rolling back:

- No new migration in the release: roll back.
- New migrations that only add (tables, nullable columns, indexes): roll back; the previous
  version ignores what it doesn't use.
- A migration that changed or removed something the previous version needs: don't roll back the
  image. Fix forward with a new release, or, when data is wrong, restore the logical export taken
  before the migration ([backup and restore](backup-and-restore.md)).

Keep the previous digest in the deploy notes of each release so a rollback never has to search
for it. The steps for the launch itself are rehearsed in KAN-170.

## Restore from backup

Follow the [restore runbook](backup-and-restore.md#restore-runbook). Production restores into a
new DigitalOcean cluster at a chosen point in the last seven days, then the app is pointed at it.

## Rotate a secret

Rotate at once when a secret may have leaked or someone with access left; otherwise on each
secret's schedule. Put the new value in `deploy/.env` (or the secret store it comes from), deploy,
then retire the old value.

| Secret | How | Downtime |
|---|---|---|
| Access-token signing keys (`ACCESS_TOKEN_*_KEYS`) | Put the new key first in the list, deploy, remove the old key after `ACCESS_TOKEN_TTL` ([environments](environments.md#proxy-trust-and-cors)) | None; to sign everyone out at once, replace the list instead |
| Encryption key set (`SECRETS_KEYSET`) | Add and promote a new key with Tinkey, deploy, let the re-encryption job run, then remove the old key ([secret encryption](secret-encryption.md#rotate-the-key)) | None |
| Database logins (`DATABASE_PASSWORD`, `POSTGRES_PASSWORD`) | Staging: change the password in `.env` and run the login script ([environments](environments.md#database-logins)), then restart the app. Production: change it in the DigitalOcean control panel, then in `.env`, then restart the app | A restart |
| Platform SMTP (`MAIL_PASSWORD`) | Create the new password at the mail provider, update `.env`, restart the app, revoke the old one | A restart; mail waits in its retried tasks |
| Cloudflare Turnstile (`TURNSTILE_SECRET_KEY`) | Rotate it in the Cloudflare dashboard, update `.env`, restart the app | A restart |
| MQTT accounts (`MQTT_WORKER_PASSWORD`, `MQTT_PRINTER_ACCOUNTS`) | Change the password in `.env`, restart the broker and the app; for a printer, set the same password on the printer | Printing pauses for the restart; jobs are retried |
| SonarCloud token | [SonarCloud token renewal](sonarcloud-token.md) | None |

Restaurants' own SMTP passwords and each location's Stripe secret key and webhook signing secret
are stored encrypted with `SECRETS_KEYSET`, per location; there is no platform-wide Stripe key.
To rotate a location's Stripe secret key, create a new secret key in that location's Stripe
account, save it in the location's Stripe settings, then delete the old key in Stripe. For the
webhook signing secret, roll it in Stripe with the old one kept active (Stripe allows up to seven
days), save the new one in the location's Stripe settings, then let the old one expire. The app
drops its cached Stripe client when a location's settings change.

## Printer or broker outage

Kitchen tickets go from the app to the printers through the MQTT broker ([environments](environments.md#printer-broker)).

1. **One printer or all?** A printer is shown offline once it has sent no heartbeat for
   `PRINTER_OFFLINE_AFTER` (90 seconds). One offline printer is that restaurant's network, power or
   paper; ask them to check it. Every printer offline points at the broker.
2. **The broker.** `dc ps mosquitto` and `dc logs --tail 100 mosquitto`. Common causes: the
   container stopped, the TLS certificate expired (the broker reads it only at start, so restart
   it after each renewal), or port 8883 closed in the firewall. Fix and `dc restart mosquitto`.
3. **The app's connection.** `dc logs app | grep 'Printer broker connection'` shows each failed or
   lost connection; the app keeps retrying on its own. A wrong `MQTT_WORKER_PASSWORD` or
   `MQTT_HOST` keeps it failing; fix `.env` and restart the app.
4. **Jobs that didn't print.** A job no printer confirms is sent up to `PRINT_MAX_ATTEMPTS` times;
   a print task that still fails is retried and then kept as a failed task. Once printers are back, run the kept tasks again
   ([background jobs](jobs.md#failed-side-effect-tasks)), or ask the restaurant to reprint from the
   order screen.

## Add a printer

A printer signs in to the broker with its own account, named after the CPU id its self-test page
shows ([environments](environments.md#printer-broker)).

1. **Broker account.** Add `CPUID:password` to `MQTT_PRINTER_ACCOUNTS` in `.env`, with a new random
   password, then `dc up -d --force-recreate mosquitto` so the broker rebuilds its password file.
   Where the plain port is on, add `-f compose.plain-printers.yaml` after `-f compose.yaml`, or
   the broker restarts without port 1883. Printing pauses for the restart and unsent jobs are
   retried. For a replacement printer, remove the old printer's pair in the same change.
2. **The printer.** Set its MQTT server to `MQTT_HOST`, port 8883 with TLS, user name its CPU id
   and the password from step 1. A printer that can't use TLS goes on the plain port only if it
   is already turned on and the restaurant's address is in the firewall rule
   ([environments](environments.md#plain-port-for-printers-without-tls)).
3. **Signed in.** `dc logs --tail 50 mosquitto` shows the CPU id as a new client, and a heartbeat
   arrives about every 30 seconds.
4. **The app.** Add the printer to the location by its CPU id (`POST
   /api/v1/locations/{locationId}/printers`), check that its status shows `"online":true`, and send
   a test page (`POST .../printers/{printerId}/test-print`). The print job's outcome should be
   `PRINTED`.

## Remove or rotate a printer account

The broker's password file is rebuilt from `MQTT_PRINTER_ACCOUNTS` on every broker start, so
removing a printer's pair and recreating the broker revokes its credential; nothing of the old
account is kept. Removing the printer in the app alone does not revoke the broker account.

1. **Revoke.** Delete the printer's `CPUID:password` pair from `MQTT_PRINTER_ACCOUNTS` in `.env`
   (for a rotation, replace the password instead), then `dc up -d --force-recreate mosquitto`,
   adding `-f compose.plain-printers.yaml` after `-f compose.yaml` where the plain port is on.
   The old password stops working at that start; printing pauses for the restart.
2. **Rotate on the printer.** For a rotation, set the new password on the printer itself, then
   check it signs in and heartbeats as in "Add a printer" step 3. For a removal, also remove the
   printer from its location in the app.
3. **Worker account.** Rotating `MQTT_WORKER_PASSWORD` needs the same new value in the app's
   environment and a restart of both the broker and the app (see the rotation table above).

## Stripe webhook failures and replays

Each location's Stripe account sends its events to `https://<api-domain>/webhooks/stripe/<location id>`.
The app checks the signature with that location's webhook signing secret, stores the event once,
answers 200 straight away, and processes it in a background task (`payment-stripe-event`). A
redelivered event is answered 200 again and never processed twice.

1. **What Stripe sees.** In the location's Stripe Dashboard, open the webhook endpoint and its
   Event deliveries tab: each failed delivery shows the status the app answered.

   | Answer | Meaning | What to do |
   |---|---|---|
   | 400 `WEBHOOK_SIGNATURE_INVALID` | Wrong signing secret, a body changed on the way, or a signature older than Stripe's five-minute tolerance | Compare the endpoint's secret with the location's saved one; check the reverse proxy passes the body unchanged; check the host's clock is synchronized (NTP) |
   | 422 `PAYMENTS_NOT_CONFIGURED` | The location has no webhook signing secret saved | Save the endpoint's signing secret in the location's Stripe settings |
   | 404 | No such location | Check the location id in the endpoint's URL |
   | 413, timeout, connection error | The reverse proxy or the host refused or dropped it | Check the proxy's body limit (8 MB) and that the API domain is reachable |
   | 5xx | The app failed to store it | Incident triage; Stripe retries on its own |

2. **Replays.** Stripe retries a failed delivery on its own for up to three days in live mode. Once
   the cause is fixed, resend anything older or urgent: **Resend** on the event in the Dashboard
   (up to 15 days after the event) or `stripe events resend <event id> --webhook-endpoint=<endpoint id>`
   with the Stripe CLI (up to 30 days). Resending is always safe: an event already stored is
   answered 200 and not processed again.
3. **Stored but not processed.** Events the app received but hasn't finished:

   ```sql
   SELECT created_at, location_id, event_type, external_event_id, status, attempts, error
   FROM integration_events
   WHERE provider = 'STRIPE' AND direction = 'INBOUND' AND status IN ('RECEIVED', 'FAILED')
   ORDER BY created_at;
   ```

   A `RECEIVED` row older than a few minutes means its task is waiting or failing: look for
   `payment-stripe-event` in [background task backlog](#background-task-backlog) and run the kept
   task again once the cause is fixed. Event types the app doesn't handle are marked `IGNORED`;
   that is expected.

## Background task backlog

Emails, print jobs and other side effects are db-scheduler tasks written with the change that
causes them ([background jobs](jobs.md)).

1. **Due but not running**, and **failing**: run the two queries in
   [where tasks live](jobs.md#where-tasks-live). An old due task means the scheduler isn't keeping
   up or isn't running; failures name the task.
2. **Not keeping up**: check the app is healthy and the database pool isn't exhausted (incident
   triage, step 2). Four tasks run at once per instance (db-scheduler `threads` in
   `application.yml`); raising it is a code change, made together with `DATABASE_POOL_MAX_SIZE`.
3. **Failing**: the `Job run finished` lines with `outcome=FAILED` and the logged exception give
   the cause, for example the SMTP server refusing mail. Fix the cause, then run the kept tasks
   again ([failed side-effect tasks](jobs.md#failed-side-effect-tasks)).

## Rate-limit tuning

Sign-in, sign-up, password, email and reprint endpoints are limited per client address, and per
user when signed in (`dishpatch.rate-limit` in `application.yml`). Over the limit the answer is
429 with `Retry-After`. Each limit can be changed in `deploy/.env` without a code change:

| Setting | Default | Endpoint |
|---|---|---|
| `RATE_LIMIT_SIGN_IN` | 10 a minute | `POST /api/v1/auth/login` |
| `RATE_LIMIT_SIGN_UP` | 5 a minute | `POST /api/v1/auth/register` |
| `RATE_LIMIT_PASSWORD_FORGOT` | 5 per 15 minutes | `POST /api/v1/auth/password/forgot` |
| `RATE_LIMIT_PASSWORD_RESET` | 10 per 15 minutes | `POST /api/v1/auth/password/reset` |
| `RATE_LIMIT_PASSWORD_CHANGE` | 5 per 15 minutes | `POST /api/v1/auth/password/change` |
| `RATE_LIMIT_EMAIL_CHANGE` | 5 per 15 minutes | `POST /api/v1/me/email` |
| `RATE_LIMIT_EMAIL_CONFIRM` | 10 per 15 minutes | `POST /api/v1/auth/email/confirm` |
| `RATE_LIMIT_REPRINT` | 20 a minute | reprinting an order |
| `RATE_LIMIT_TEST_PRINT` | 5 a minute | a printer's test page |

- **Real users get 429.** Count them per endpoint from the app's `Request completed` lines
  (`"status":429` with the `route`), and find the client addresses in the reverse proxy's access
  log; the app doesn't log addresses. If many users share one address (a restaurant's network, a
  carrier's NAT), raise that endpoint's limit a step at a time. If the app sees every client with
  the proxy's address, the proxy isn't trusted: fix `TRUSTED_PROXIES`
  ([environments](environments.md#proxy-trust-and-cors)), don't raise limits.
- **Abuse gets through.** Lower the limit for that endpoint. Repeated failed sign-ins already
  bring in the Turnstile check and lock the account for a while.
- Change one setting at a time, run `dc up -d`, and watch the 429 count for a day. The counts live
  in each instance's memory, so a restart starts them fresh.
