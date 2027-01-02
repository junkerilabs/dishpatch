# Runbooks

What to do when something goes wrong in staging or production (KAN-203). Each runbook starts from
what you see, says what to check, then what to do. They link to the pages that already explain
the parts in depth rather than repeating them. No secret or credential belongs on this page or
any page it links to.

Paths and commands assume the deploy directory on the host (`/opt/dishpatch/deploy` by default,
also on staging; see [environments](environments.md)) and `docker compose -f compose.yaml`, shortened below to `dc`.

| Runbook | Start here when |
|---|---|
| [Incident triage](#incident-triage) | anything looks wrong and the cause isn't obvious |
| [Deploy and roll back](#deploy-and-roll-back) | a release has to go out or come back |
| [Operator authenticator rollout and recovery](#operator-authenticator-rollout-and-recovery) | the operator authenticator step first goes out, an operator alert arrives, or an operator lost their authenticator |
| [Restore from backup](#restore-from-backup) | data is lost or damaged |
| [Rotate a secret](#rotate-a-secret) | a secret leaked, a person with access left, or a rotation is due |
| [Printer or broker outage](#printer-or-broker-outage) | kitchen tickets stop printing |
| [Add a printer](#add-a-printer) | a restaurant gets a new or replacement printer |
| [Stripe webhook failures and replays](#stripe-webhook-failures-and-replays) | Stripe shows failed deliveries, or a payment's outcome is missing |
| [Stripe Connect](#stripe-connect) | a restaurant's onboarding is stuck, a refund stays pending, a payment is disputed, or a location's fee payer changes |
| [DoorDash deliveries](doordash.md#when-something-goes-wrong) | a DoorDash driver is not booked, not cancelled, or an order does not follow its delivery |
| [Storefront domain lost its record](#storefront-domain-lost-its-record) | the log says `STOREFRONT_DOMAIN_ALERT`, or a restaurant's domain stopped opening its website |
| [Background task backlog](#background-task-backlog) | emails, print jobs or other side effects are late or missing |
| [Rate-limit tuning](#rate-limit-tuning) | real users get 429 answers, or abuse gets through |
| [Locked-out operator](#locked-out-operator) | a platform operator cannot sign in |

When alerts are set up (KAN-169), each alert links to the runbook here that handles it.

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
   that request has the same `requestId`: `dc logs app | grep <request id>`. The lines' `traceId`
   also finds the background tasks it started, and its trace where [tracing](tracing.md) is on.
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

### Orders to eat in and orders taken at a till across a rollback

V603 to V610 only add or widen (KAN-362 to KAN-372), so rolling back past them is safe while nobody
has used what they are for. After that the previous version can't read some rows, and every list
that holds one answers 500: an order to eat in, an order that was served, an order with no contact
details, and an audit event of a paired device. Then fix forward. To see whether there are any:

```sql
SELECT EXISTS (SELECT 1 FROM orders WHERE channel <> 'WEBSITE')
    OR EXISTS (SELECT 1 FROM audit_events WHERE actor_type = 'DEVICE');
```

V619 only adds or widens too, and rolling back past it is safe while nobody has changed an order at
a till, sold an item that is not on the menu or recorded a card on the restaurant's own machine.
After that the previous version can't read a custom item or a card payment, and counts dishes that
staff took off again, so fix forward. To see whether there are any:

```sql
SELECT EXISTS (SELECT 1 FROM orders WHERE changed_at IS NOT NULL OR payment_method = 'CARD_AT_TILL')
    OR EXISTS (SELECT 1 FROM order_items WHERE menu_item_id IS NULL);
```

V625 only widens checks, and rolling back past it is safe while nobody has recorded an order as paid
to Grubhub, DoorDash or Uber Eats. After that the previous version can't read such an order, so fix
forward. To see whether there are any:

```sql
SELECT EXISTS (SELECT 1 FROM orders WHERE payment_method IN ('GRUBHUB', 'DOORDASH', 'UBER_EATS'));
```

V628 adds a table and empty columns and widens checks. Rolling back past it is safe while nobody has
recorded an order as paid with one of the restaurant's own ways to pay. After that, fix forward:

```sql
SELECT EXISTS (SELECT 1 FROM orders WHERE payment_method = 'CUSTOM_TENDER');
```

V629 only adds two empty columns, so rolling back past it is safe at any time.

V641 only adds columns that the previous version doesn't read, so rolling back past it is safe at
any time: the kitchen's tickets show without the chosen icons and colors meanwhile.

V675 only adds columns that the previous version doesn't read, so rolling back past it is safe at
any time. Meanwhile tickets stand in their usual order, and every dish of an order for later starts
at the same time.

V745.1 only adds a table that the previous version doesn't read, so rolling back past it is safe at any
time: every till then shows all three delivery services again.

### Token versions and session caps across a rollback

V548 (KAN-249, KAN-250) only adds columns, so rolling back past it is safe without a restore:

- `users.token_version` and `platform_operators.token_version` default to 0. The previous version
  doesn't read or raise them, so after a rollback a role, status or password change takes effect
  at access token expiry again, as before. After the upgrade that follows, tokens issued by the
  previous version carry no version and pass until they expire, within minutes.
- `family_expires_at` on both refresh token tables stays nullable for this release. A family the
  previous version wrote without it ends when its current token does. Make it `NOT NULL` in a later
  release, once no instance of the previous version can run.

### Password hashes across a rollback

From KAN-189 on, new passwords, recovery codes and printer codes are stored as Argon2id hashes, and
a bcrypt hash is replaced when its owner signs in. A release from before it can't read them: after
a rollback, everyone who signed in or changed a password since the upgrade gets a server error at
sign-in. Fix forward instead. If the rollback can't be avoided, those people need a password
reset, which works on the older release.

How many accounts are still on bcrypt, run as the schema owner:

```sql
SELECT kind,
       count(*) AS accounts,
       count(*) FILTER (WHERE password_hash NOT LIKE '{argon2id}%') AS still_bcrypt,
       round(100.0 * count(*) FILTER (WHERE password_hash NOT LIKE '{argon2id}%') / count(*), 1)
         AS percent_bcrypt
FROM (SELECT 'users' AS kind, password_hash FROM users
      UNION ALL
      SELECT 'operators', password_hash FROM platform_operators) AS accounts
GROUP BY kind;
```

An account that never signs in again keeps its bcrypt hash, which stays safe to verify.

### Operator sessions across a rollback

Operator sessions started by code from before the authenticator app step (V453) are marked as
not having passed it, and the app refuses to refresh them (KAN-244), so an older instance during
a rolling deploy or a rollback can't hand out a session that later claims both steps. Two steps
keep that window closed:

- Before a release that first adds V453 or V472, stop every older instance before the new one
  migrates. Don't run old and new side by side against the same database.
- After any rollback past V453 and the upgrade that follows, end every operator session so each
  operator signs in again with their code:

  ```sql
  DELETE FROM operator_refresh_tokens;
  ```

  Operators lose only their sessions; their accounts and authenticators are untouched. Tell
  on-call before running it, since every signed-in operator is signed out.

Keep the previous digest in the deploy notes of each release so a rollback never has to search
for it. The steps for the launch itself, rollback included, are rehearsed in staging with the
[launch rehearsal](launch-rehearsal.md) (KAN-170).

## Operator authenticator rollout and recovery

Platform operators sign in with a password and then an authenticator app code (KAN-199). Until an
operator sets up an authenticator, their password alone sets one up, so each operator does it the
moment the release is out, while someone watches. Resetting an operator's authenticator opens
that window again.

**Rehearsal: pending.** To be run on staging once it exists (KAN-197); until then this procedure
has not been rehearsed.

### Before the deploy

1. **The web app speaks the new sign-in.** An older web app breaks operator sign-in, because the
   password step no longer starts a session. The contract (`docs/api/openapi.json`, paths under
   `/api/v1/platform/auth`):
   - `GET /csrf` sets the `__Host-XSRF-TOKEN` cookie; every `POST` below sends it back in `X-XSRF-TOKEN`.
   - `POST /login` with `{"email", "password"}` answers `{accessToken, tokenType, expiresAt,
     nextStep}` and **no refresh cookie**. The token only opens the second step, for the operator
     access-token lifetime (`OPERATOR_ACCESS_TOKEN_TTL`, 5 minutes by default).
   - `nextStep: SET_UP_AUTHENTICATOR`: `POST /totp/enrolment` (bearer: the password-step token)
     answers `{secret, otpauthUri, qrCode}`; show the QR code (a PNG data URL) and the secret for
     typing in. Then `POST /totp/enrolment/confirm` with `{"code"}` (six digits) answers
     `{accessToken, tokenType, expiresAt, recoveryCodes}` and sets the `operator_refresh_token`
     cookie. Show the ten recovery codes once and ask the operator to store them.
   - `nextStep: ENTER_CODE`: `POST /totp/verify` with `{"code"}` answers `{accessToken,
     tokenType, expiresAt}` and sets the cookie; or `POST /totp/recovery` with a recovery code
     answers the same plus `recoveryCodesLeft`.
   - `POST /refresh` and `POST /logout` work with the cookie as before. A wrong code answers 422
     `INVALID_SECOND_FACTOR_CODE`; a step out of order 409 `SECOND_FACTOR_ALREADY_SET_UP` or
     `SECOND_FACTOR_NOT_SET_UP`; an expired password-step token 401, so sign in again.
2. **`SECRETS_KEYSET` is set and is the environment's own.** The app does not start without a
   readable key set, but a key set from another environment starts fine and then can't read the
   authenticators set up with the right one ([secret encryption](secret-encryption.md)).
3. **The host clock is synced.** Codes are checked against the server's clock with one 30-second
   step of drift. On the host, `timedatectl` shows `System clock synchronized: yes` and
   `chronyc tracking` (or `timedatectl timesync-status`) shows an offset well under a second.
4. **At least two operators will exist.** Each one can reset the other's authenticator through
   the API. Invite the second as an administrator, or add them with the
   [setup command](../../README.md#first-platform-operator) and
   `DISHPATCH_OPERATOR_SETUP_FORCE=true`. With a single operator, the only way back from a lost
   device and lost recovery codes is the break-glass command below.
5. **Tell on-call.** V453 and V472 end every operator session when they run: each operator signs
   in again, this time with the new step. Stop older instances first (see
   [operator sessions across a rollback](#operator-sessions-across-a-rollback)).

### During the deploy

Each operator signs in and sets up their authenticator straight away, while another person
watches the alerts. Every setup raises an operator security alert: a log line

```
OPERATOR_SECURITY_ALERT action=OPERATOR_TOTP_ENROLLED operator=<id> actor=<id>
```

(`dc logs app | grep OPERATOR_SECURITY_ALERT`) and an email, "Platform operator security alert",
to the active admin operators and the operator it happened to. A setup nobody expected means
someone else has that operator's password: reset that operator's authenticator at once, check the
platform audit log and start an incident.

The same alert fires for an authenticator reset (`OPERATOR_TOTP_RESET`,
`OPERATOR_TOTP_RESET_BREAK_GLASS`), a recovery code used, a lockout, a new operator, and a refresh
refused for missing the second step. Once alerts are set up (KAN-169), alert on the log line.

### After the deploy

Every operator has a confirmed authenticator. This read-only query answers two equal numbers:

```sql
SELECT (SELECT count(*) FROM platform_operators WHERE status = 'ACTIVE') AS active_operators,
       (SELECT count(*) FROM operator_totp_enrolments e
          JOIN platform_operators o ON o.id = e.operator_id
         WHERE o.status = 'ACTIVE' AND e.confirmed_at IS NOT NULL) AS enrolled_operators;
```

### Reset and recovery

- **An operator lost their device** but kept their recovery codes: they sign in with a recovery
  code, then ask another operator to reset their authenticator.
- **An operator forgot their password, or lost both**: another administrator sends
  `POST /api/v1/platform/operators/{operatorId}/sign-in-reset` with `{"authenticatorToo": true}`
  when the authenticator is lost too. The operator is signed out, gets an emailed link that works
  once, and chooses a password nobody else knows. Prefer this to the two resets below: after it the
  old password sets up no authenticator.
- **Another operator resets it** (`DELETE /api/v1/platform/operators/{operatorId}/totp`). This
  ends their sessions and reopens setup, so the operator signs in and sets up a new authenticator
  at once, while the person who reset it watches for the alert.
- **Break-glass**, for an operator, usually the only one, who lost both their device and their
  recovery codes: on the production host run the
  [reset command](../../README.md#reset-an-operators-authenticator-break-glass) with their email.
  It removes the authenticator and recovery codes, ends their sessions, clears any lockout, writes
  `OPERATOR_TOTP_RESET_BREAK_GLASS` to the platform audit log and alerts the admin operators and
  the operator. The operator then signs in and sets up a new authenticator immediately. Write the use into the
  incident record.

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
| Access-token private keys (`ACCESS_TOKEN_*_PRIVATE_KEYS`), when set | Add the new key second, deploy, move it first ten minutes later, remove the old key after `ACCESS_TOKEN_TTL` ([environments](environments.md#proxy-trust-and-cors)) | None; to sign everyone out at once, replace the list instead |
| Encryption key set (`SECRETS_KEYSET`) | Add and promote a new key with Tinkey, deploy, let the re-encryption job run, then remove the old key ([secret encryption](secret-encryption.md#rotate-the-key)) | None |
| Database logins (`DATABASE_PASSWORD`, `POSTGRES_PASSWORD`) | Staging: change the password in `.env` and run the login script ([environments](environments.md#database-logins)), then restart the app. Production: change it in the DigitalOcean control panel, then in `.env`, then restart the app | A restart |
| Platform SMTP (`MAIL_PASSWORD`) | Create the new password at the mail provider, update `.env`, restart the app, revoke the old one | A restart; mail waits in its retried tasks |
| Cloudflare Turnstile (`TURNSTILE_SECRET_KEY`) | Rotate it in the Cloudflare dashboard, update `.env`, restart the app | A restart |
| MQTT accounts (`MQTT_WORKER_PASSWORD`, `MQTT_PRINTER_ACCOUNTS`) | Change the password in `.env`, restart the broker and the app; for a printer, set the same password on the printer. A printer the app gave a login rotates without a restart ("Remove or rotate a printer account") | Printing pauses for the restart; jobs are retried |
| SonarCloud token | [SonarCloud token renewal](sonarcloud-token.md) | None |

Restaurants' own SMTP passwords are stored encrypted with `SECRETS_KEYSET`, per tenant.
Restaurants never give Dishpatch Stripe keys: every Stripe call uses the platform's key with the
location's connected account (ADR 0019). To rotate `STRIPE_SECRET_KEY`, create a new secret key
in Dishpatch's Stripe account, update `.env`, restart the app, then delete the old key in Stripe.
For a webhook signing secret (`STRIPE_CONNECT_WEBHOOK_SECRET`, `STRIPE_WEBHOOK_SECRET`), roll it in
Stripe with the old one kept active (Stripe allows up to seven days), update `.env`, restart the
app, then let the old one expire.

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
   A job that was not received and names no printer means the location has printers, but none for
   that document: a kitchen ticket goes only to a kitchen printer and a receipt only to a receipt
   printer, unless the location has a single printer. The restaurant adds one with that role.
   Tickets with `NO PRINTER` and a station's name mean that no kitchen printer has that station
   (KAN-389), which `dc logs app | grep 'no printer for the stations'` shows too: give a printer
   that station (`PUT .../printers/{printerId}/stations`), or leave one without stations, which
   prints whole orders.
5. **Dropped printer traffic.** The app bounds what printers can make it do (KAN-272): messages
   over 1 KB, more than 500 messages a second in all, more than 60 status updates a minute for one
   printer, replies past a job's limit and messages past a full listener queue are dropped and
   counted, with at most one warning a minute in `dc logs app | grep 'Dropping printer traffic'`.
   Messages naming a printer that isn't claimed are ignored without being counted, because a
   printer heartbeats while it is being set up. `/actuator/prometheus` shows
   `dishpatch_printer_messages_dropped` (a count since start), `dishpatch_printer_messages_queued`
   and `dishpatch_printer_broker_subscribed` (0 while the subscriptions are missing). A rising
   drop count with every printer still online is one printer misbehaving; remove or rotate its
   account below.

## Add a printer

A printer signs in to the broker with its own account, named after the CPU id its self-test page
shows ([environments](environments.md#printer-broker)). The app gives that account out and takes it
back while the broker runs (KAN-293), so adding, replacing or removing a printer never restarts the
broker.

Steps 1 and 5 are done by the restaurant's manager or owner, or by any operator working inside
the restaurant (`POST /api/v1/platform/tenants/{tenantId}/operator-access`, then the same
endpoints with that token; KAN-408). Either way the claim takes the code the printer prints, and
what an operator does is written to the restaurant's audit log.

1. **The app.** Add the printer to the location by its CPU id (`POST
   /api/v1/locations/{locationId}/printers`). It shows as unclaimed and gets no orders yet
   (KAN-269); the claim code it tries to print goes nowhere until step 3.
2. **Its first login, from an operator.** A CPU id is printed on the printer and proves nothing, so
   the restaurant can't get the first login itself. An operator, with an authenticator code
   entered in the last five minutes, first checks with
   the restaurant that the printer is theirs (for example a photo of its self-test page), then asks
   for one with `POST /api/v1/platform/printers/{cpuId}/broker-login`. The answer holds the
   broker's address, port, whether to use TLS, the user name (the CPU id) and a new password,
   shown only this once; pass it to whoever sets up the printer. It is refused with 404 until some
   restaurant has added the CPU id, and asking again replaces the login. A claim code printed
   before this login stops working; step 5 prints a new one. Once a restaurant has
   claimed the printer it is refused with 409: its login is then replaced from inside that
   restaurant, as in "Remove or rotate a printer account". The audit log shows
   `PRINTER_LOGIN_ISSUED` against the CPU id, or `PRINTER_LOGIN_REFUSED`. Before giving a login for a CPU id that is in
   `MQTT_PRINTER_ACCOUNTS`, check it is the same restaurant's printer.
3. **The printer.** In the printer's settings, set the MQTT server, port, TLS, user name and
   password from step 2. A printer that can't use TLS goes on the plain port only if it is already
   turned on and the restaurant's address is in the firewall rule
   ([environments](environments.md#plain-port-for-printers-without-tls)); the plain port takes only
   accounts from `MQTT_PLAIN_PRINTER_ACCOUNTS`, each with a password no other account uses (KAN-270).
   Under Network, Cloud (MQTT), Client settings, set "Heartbeat topic" to `heartbeat/<CPU id>` and
   "Print-result topic" to `PrintSuccess/<CPU id>`, each with its own Apply (KAN-293). The broker
   lets only this printer write there, and once the app hears it there, its status counts only
   from those topics, so no other printer can report in its name. A printer left on `heartbeat`
   and `PrintSuccess` keeps working as before. To go back, set the two boxes to `heartbeat` and
   `PrintSuccess` again; a printer the app has already heard on its own topics then shows offline
   until it is removed and added again, which clears that.
4. **Signed in.** `dc logs --tail 50 mosquitto` shows the CPU id as a new client, and a heartbeat
   arrives about every 30 seconds.
5. **Claim.** Print a new code (`POST .../printers/{printerId}/claim-code`) and type it in within
   15 minutes (`POST .../printers/{printerId}/claim` with `{"code": "..."}`). Once claimed, check
   that its status shows `"online":true`, and send a test page (`POST
   .../printers/{printerId}/test-print`). The print job's outcome should be `PRINTED`.
   A code that is refused looks the same whatever the reason, so if a correct code is refused,
   check whether another restaurant has claimed the same CPU id (the audit log shows
   `PRINTER_CLAIM_FAILED`).
6. **Its stations, if the kitchen has any.** A kitchen printer prints whole orders. To print only
   what some stations make, a manager sends their ids from `GET .../kitchen-setup` to `PUT
   .../printers/{printerId}/stations`; an empty list goes back to whole orders (KAN-389).

Printers set up before KAN-293 keep their pairs in `MQTT_PRINTER_ACCOUNTS`, which the broker reads at
each start; both kinds of account work side by side. To move a claimed one over, its manager gives
it a login as in "Remove or rotate a printer account" step 1, sets it on the printer, then you remove
its pair from `MQTT_PRINTER_ACCOUNTS`.

## A location with its own printer broker

A restaurant that runs its own MQTT broker can print through it instead of the platform's
(KAN-210). Only its owner can switch, with `PUT
/api/v1/admin/locations/{locationId}/printer-broker`; `DELETE` goes back to the platform's.

1. **What the broker needs.** A public address, TLS with a certificate from a public authority, an
   account for the platform that may publish to every `Prn<CPU id>` topic and read the reply and
   heartbeat topics, and an account for each printer, which the restaurant makes on its own broker:
   the app gives broker logins only for the platform's broker and refuses with
   `PRINTER_USES_OWN_BROKER` here.
2. **Order of work.** Switch the location, then point its printers at the same broker. Until both
   are done they show as offline and jobs end as not received. A printer that was claimed stays
   claimed; a new one is claimed through the broker the location uses.
   Going back to the platform's broker ends every claim at the location, because a claim counts only
   on the broker its code was printed through. Give each printer a first login again and claim it
   ("Add a printer", steps 2 to 5); until then it gets no orders.
3. **The connection test.** Switching first connects, signs in and subscribes. When that fails the
   answer is 422 `PRINTER_BROKER_REFUSED` with the reason, and the location keeps the broker it
   had. Mosquitto doesn't report a topic its access rules forbid, so if the test passes but a
   printer stays offline, check that the account may read both topics.
4. **Later trouble.** The app reconnects on its own and looks the address up again each time.
   `Could not open location {id}'s own printer broker` in the log names a location whose broker
   can't be used. Changes are in the audit log as `PRINTER_BROKER_CHANGED` and
   `PRINTER_BROKER_REMOVED`.

## Remove or rotate a printer account

**Accounts the app gave out (KAN-293).**

1. **Rotate.** A manager asks with `POST .../printers/{printerId}/broker-login` on a claimed
   printer for a new password; an unclaimed printer is refused with `PRINTER_NOT_CLAIMED`. The old one stops working at once and the printer is signed out, so set the new one
   on the printer straight away. The audit log shows `PRINTER_LOGIN_ISSUED`. A printer whose old
   login is a pair in `MQTT_PRINTER_ACCOUNTS` is not signed out and that pair keeps working: after
   a suspected leak, also remove the pair as below.
2. **Revoke.** Remove the printer from its location in the app (`DELETE
   .../printers/{printerId}`). Within a minute the broker drops its account and signs it out,
   unless another restaurant still has a printer with that CPU id. The job behind this runs every
   20 seconds and logs `Took back the broker logins of N removed printers`; while the broker is
   down it catches up at its next run.

**Accounts in `MQTT_PRINTER_ACCOUNTS`.** The broker's password file is rebuilt from it on every
broker start, so removing a printer's pair and recreating the broker revokes its credential.
Removing the printer in the app alone does not revoke such an account.

1. **Revoke.** Delete the printer's `CPUID:password` pair from `MQTT_PRINTER_ACCOUNTS` in `.env`,
   and from `MQTT_PLAIN_PRINTER_ACCOUNTS` where it uses the plain port (for a rotation, replace
   the password instead), then `dc up -d --force-recreate mosquitto`,
   adding `-f compose.plain-printers.yaml` after `-f compose.yaml` where the plain port is on.
   The old password stops working at that start; printing pauses for the restart.
2. **Rotate on the printer.** For a rotation, set the new password on the printer itself, then
   check it signs in and heartbeats as in "Add a printer" step 4. For a removal, also remove the
   printer from its location in the app.

**Worker account.** Rotating `MQTT_WORKER_PASSWORD` needs the same new value in the app's
environment and a restart of both the broker and the app (see the rotation table above). The
worker also gives out and takes back printer accounts, so the app can't do either while its
password is out of step.

## Stripe webhook failures and replays

Stripe sends events about each restaurant's connected account to
`https://<api-domain>/webhooks/stripe/connect`, and events about Dishpatch's own account, such as
application fees, to `https://<api-domain>/webhooks/stripe/platform`
([Stripe Connect setup](stripe-connect.md#webhook-endpoints)). The app checks the signature with
that endpoint's signing secret, finds the location whose connected account the event names, stores
the event once, answers 200 straight away, and processes it in a background task
(`payment-stripe-event`). A redelivered event is answered 200 again and never processed twice.

1. **What Stripe sees.** In Dishpatch's Stripe Dashboard, open Developers > Webhooks, the endpoint
   and its Event deliveries tab: each failed delivery shows the status the app answered.

   | Answer | Meaning | What to do |
   |---|---|---|
   | 400 `WEBHOOK_SIGNATURE_INVALID` | Wrong signing secret, a body changed on the way, or a signature older than Stripe's five-minute tolerance | Compare the endpoint's secret with `STRIPE_CONNECT_WEBHOOK_SECRET` or `STRIPE_WEBHOOK_SECRET`; check the reverse proxy passes the body unchanged; check the host's clock is synchronized (NTP) |
   | 400 `WEBHOOK_SIGNATURE_INVALID` with `Refused a Stripe webhook: its body is over` in the log | A body over 1 MB, which Stripe never sends | Nothing, unless Stripe shows the failed delivery; then raise `StripeWebhooks.MAX_BODY_BYTES` |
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
4. **Events for an unknown account.** A signed event that names no connected account a location
   has is answered 200, kept aside and never processed:

   ```sql
   SELECT created_at, endpoint, account_id, event_type, external_event_id
   FROM stripe_unrouted_events
   ORDER BY created_at DESC;
   ```

   Usually the account was connected outside Dishpatch, or the location's account row is missing.
   Once the account belongs to a location, resend the event from the Dashboard: it is then stored
   under that location and processed.

## Storefront domain lost its record

Every six hours the app looks up the DNS record of each verified storefront domain
(`platform-domain-check`, settings under `dishpatch.domain-checks`). Without the record the domain
may belong to someone else by now, so the app logs a line that starts with `STOREFRONT_DOMAIN_ALERT`
with `tenantId`, `tenantDomainId` and one of these in `state`:

| State | What happened | Do this |
| --- | --- | --- |
| `NEVER_SEEN` | The domain was added before records were asked for. It goes on working | Ask the restaurant to publish the record; the console shows its name and value |
| `JUST_MISSING`, `STILL_MISSING` | A record that used to be there is gone. Links in emails no longer use the domain | Ask the restaurant whether the domain is still theirs, and to put the record back. The next check finds it, or verify the domain in the console to check at once |
| `UNVERIFIED` | The record was gone for seven days. The domain no longer opens the website | Once the record is back, verify the domain in the console |

The platform's audit log has `TENANT_DOMAIN_RECORD_MISSING` and `TENANT_DOMAIN_UNVERIFIED`. When DNS
gives no answer, nothing changes until the next check.

## Stripe Connect

Each location takes card payments on its own Stripe account, connected to Dishpatch's platform
account; every Stripe call uses the platform key on that connected account
([Stripe Connect setup](stripe-connect.md)). The app keeps each account's status in
`payment_accounts`, updated from Stripe's `account.updated` and `account.application.deauthorized`
events ([webhook failures](#stripe-webhook-failures-and-replays)). The Dishpatch fee on each
payment, and its return after a lost dispute, are not built yet (KAN-222 to KAN-226); this section
grows with them.

### Onboarding stuck or Stripe needs more information

1. **Where it stands.** The owner opens their payments page, which reads
   `GET /api/v1/admin/locations/{locationId}/payments/account` live from Stripe. `state` is
   `NOT_STARTED`, `ONBOARDING` (details not submitted), `RESTRICTED` (Stripe needs something:
   `requirementsDue` lists it), `ACTIVE` or `DISCONNECTED`. To look without the owner, read the
   saved status. Each `account.updated` event and each owner read refresh it, and `status_as_of`
   says when Stripe reported it:

   ```sql
   SELECT location_id, external_id, charges_enabled, payouts_enabled, details_submitted,
          requirements_due, status_as_of, disconnected_at
   FROM payment_accounts WHERE location_id = '<location id>';
   ```

2. **Start again.** The owner presses the onboarding button again
   (`POST /api/v1/admin/locations/{locationId}/payments/onboarding`). Each call returns a new
   single-use Stripe link for the same account, so an expired or lost link is never a problem.
   Coming back to the return page doesn't mean Stripe has everything: the status above does.
3. **Stripe refuses.** The call answers 502 `PAYMENT_PROVIDER_FAILED` and the app log shows
   `Stripe could not ... (request <id>, code <code>)`. Look up the request id in the platform
   account's Dashboard (Developers > Logs). The audit log has `PAYMENT_ACCOUNT_CREATED` and
   `PAYMENT_ONBOARDING_STARTED` for each attempt.

### An account can no longer take payments

When Stripe turns off charges on an account, or the restaurant disconnects it from Dishpatch, the
app log shows `Location <id> can no longer take card payments on account <acct>: CHARGES_DISABLED`
(or `DISCONNECTED`). The audit log records `PAYMENT_ACCOUNT_STATUS_CHANGED` or
`PAYMENT_ACCOUNT_DISCONNECTED`. Nothing alerts the owner yet. From then on, new card payments at
that location answer 422 `PAYMENTS_NOT_CONFIGURED`.

1. **Charges turned off.** Stripe needs something from the restaurant: `requirements_due` in the
   query above lists it, and the owner's payments page shows it. The owner opens onboarding again
   and gives it. Payments already taken can still be refunded meanwhile. The next `account.updated`
   event turns charging back on by itself.
2. **Disconnected.** `disconnected_at` is set, and the owner's page shows `DISCONNECTED`. Refunds of
   earlier payments can't be sent either: their task fails with `PAYMENTS_NOT_CONFIGURED`, is retried
   and then kept, and the refund stays `PENDING` with no `external_id`. The restaurant can still
   refund those payments from its own Stripe Dashboard. Connecting the account again, or a new
   one, is not built yet: the location keeps its one account row, and connecting answers 409
   `PAYMENT_ACCOUNT_EXISTS`.

### A restaurant with its own Stripe account

The owner connects it through Stripe's OAuth page instead of onboarding
(`POST .../payments/connect-existing`, then Stripe sends them back to `STRIPE_OAUTH_REDIRECT_URL`,
whose page calls `.../connect-existing/complete`). The page's link works for
`STRIPE_OAUTH_STATE_LIFETIME` (15 minutes) and once.

| Answer | Meaning | What to do |
|---|---|---|
| 422 `PAYMENTS_NOT_CONFIGURED` | `STRIPE_CONNECT_CLIENT_ID` is empty | Set it ([Stripe Connect setup](stripe-connect.md#restaurants-with-an-existing-stripe-account)) and restart |
| 409 `PAYMENT_ACCOUNT_EXISTS` | The location already has an account, onboarded, connected or disconnected | Use the one it has; replacing an account is not built yet |
| 422 `PAYMENT_CONNECT_REFUSED` | The owner declined on Stripe's page, the link expired, or it was used already | Start again |

The audit log records `PAYMENT_ACCOUNT_CONNECT_STARTED`, `PAYMENT_ACCOUNT_CONNECTED` and
`PAYMENT_ACCOUNT_CONNECT_FAILED`.

### A refund stays pending

A refund is sent to Stripe on the restaurant's connected account by a background task, and
settles from Stripe's refund events. The money comes from the restaurant's Stripe balance. When
the balance can't cover it, Stripe keeps it `pending` until it can, and the app shows `PENDING`
until then.

1. **Which refunds.**

   ```sql
   SELECT id, order_id, amount, status, external_id, failure_reason, created_at
   FROM refunds WHERE status = 'PENDING' ORDER BY created_at;
   ```

   One with no `external_id` hasn't reached Stripe: its task is waiting or failing (the log shows
   `Stripe could not refund ...`); see [background task backlog](#background-task-backlog). If the
   location's account is disconnected, see [above](#an-account-can-no-longer-take-payments). One
   with an `external_id` waits on Stripe. Running a kept refund task again is safe at any age: once
   Stripe's idempotency key has expired (24 hours), the task first looks for the refund among the
   payment's refunds at Stripe and sends it only when it is not there (KAN-278).
2. **Waiting on Stripe.** In the restaurant's Stripe Dashboard, or in Dishpatch's under Connected
   accounts, the refund's page says why. For a low
   balance the restaurant adds funds or waits for incoming payments; Stripe completes it on its own
   and the refund event marks it `SUCCEEDED`. A refund Stripe gives up on, or refuses for good when
   it is sent (such as `charge_disputed`), becomes `FAILED` with Stripe's reason in `failure_reason`,
   and its payment goes on the flagged-payments queue; the amount can be refunded again (KAN-334).
3. **A report that doesn't match.** `REFUND_REPORT_MISMATCHED` in the audit log means a Stripe
   refund carried this refund's id but another payment, amount or Stripe refund. It changed nothing;
   compare the two in the restaurant's Stripe Dashboard.
4. **Failed after it succeeded.** Stripe can fail a refund it reported as succeeded. The log shows
   `Refund <id> failed after it succeeded; the order still shows it`, and the audit log
   `REFUND_FAILED_AFTER_SUCCESS`. Tell the restaurant: the customer didn't get the money back.

### A payment is disputed

When a customer disputes a payment with their bank, the app flags the payment
(`payments.flag_reason`, `flagged_at`) and records `PAYMENT_DISPUTED` in the audit log. The
restaurant answers the dispute in its own Stripe Dashboard before the deadline Stripe shows.

Each active owner gets one email about a new dispute, with the order, the amount and the deadline
(KAN-234); a dispute that is already over when the app first hears of it sends none. The email is a
`notification-dispute-opened` task, retried like the other emails.

The app follows the dispute from Stripe's `charge.dispute.updated` and `charge.dispute.closed`
events (KAN-223), recording `DISPUTE_UPDATED`. Staff see each order's disputes at
`GET /api/v1/orders/{orderId}/disputes`, and a location's at
`GET /api/v1/locations/{locationId}/disputes`, newest first, with what was returned of the fee.

- **Lost:** Dishpatch returns what is left of its fee to the restaurant, its fee less what refunds
  already returned, so the restaurant never gets it twice, and records `DISPUTE_FEE_RETURNED`.
  It happens once, however often Stripe reports the close. The order counts the
  disputed amount as refunded, up to what it had left, so reports show it and nobody refunds it
  again. The same share of the loyalty points the order earned goes back (KAN-331).
- **Won:** Dishpatch keeps its fee. A closed inquiry changes nothing.
- **The fee return failed** (for example Stripe was unreachable): the event's processing fails and
  is tried again like any other Stripe event ([Stripe webhook failures and replays](#stripe-webhook-failures-and-replays)).
  Don't return the fee by hand in the Dashboard as well, or the restaurant gets it twice.

Managers and owners see open flags in the flagged-payments queue (`GET
/api/v1/payments/flagged`, managers only for their own locations) and close one with `POST
/api/v1/payments/{paymentId}/flag-resolution` and a short note of what they did (KAN-257). The
audit log records `PAYMENT_FLAG_RESOLVED` with who resolved it. The same report arriving again does
not reopen a resolved flag; a new reason does.

```sql
SELECT id, order_id, amount, flag_reason, flagged_at, flag_resolved_at FROM payments
WHERE flag_reason IS NOT NULL AND flag_resolved_at IS NULL ORDER BY flagged_at;
```

### An abandoned order keeps being left

The abandoned-order sweep asks Stripe about an unpaid order's payment. One Stripe says succeeded
marks the order paid even when its webhook never came (KAN-334). It leaves an order it can't settle
or close safely, for example one whose payment is flagged for another amount, and checks it again
later with backoff: 5 minutes, then doubling up to 24 hours (KAN-258). After 5 tries it logs `Abandoned order repeatedly left by the sweep` at
WARN with the order and location. Look at the order's payment in the restaurant's Stripe Dashboard
and settle or refund it there; a webhook or staff then moves the order on.

```sql
SELECT id, location_id, status, sweep_attempts, sweep_next_check_at FROM orders
WHERE sweep_attempts >= 5 ORDER BY sweep_attempts DESC;
```

### Change a location's fee payer

Only a platform operator can, signed in with the second step and from an allowed network:

1. `GET /api/v1/platform/tenants/{tenantId}/locations/{locationId}/fees` returns the setting, a
   preview of a sample order under each choice, and an `ETag`.
2. `PUT` the same path with `If-Match: <ETag>` and the new `feePayer`: `CUSTOMER_PLATFORM_FEE` (the
   default), `RESTAURANT`, or `CUSTOMER_ALL`, which needs `FEES_CUSTOMER_PAYS_ALL_ENABLED=true` and
   otherwise answers 422 `FEE_PAYER_NOT_AVAILABLE`. A 412 means someone changed it since you read
   it: read again.
3. The audit log records `LOCATION_FEE_PAYER_CHANGED` with the old and new values and the operator.
   The owner sees the setting, read-only, on their fees page.

The setting is stored on the location. Order pricing starts reading it with the order fee snapshot
(KAN-230), so until then changing it affects only the preview, not what customers pay.

### Put a location on a monthly plan without the Dishpatch fee

A plan made with `"waivesDishpatchFee": true` (`POST /api/v1/platform/plans`) turns the Dishpatch fee
off for the locations on it. That is fixed when the plan is made: to change it, make another plan.
Card processing is still paid as the fee payer says.

- The fee is off while the location's plan is `ACTIVE`, and while it is `CANCELED` or `PAST_DUE` with
  `paidThrough` ahead. Trials and paused plans pay the fee as usual.
- Monthly billing itself is not built, so renew by hand before the end: `PUT` the location's
  `billing` with the new `paidThrough`.
- When the period ends without that, the `location-fee-waiver-end` task sets the fee payer to
  `CUSTOMER_PLATFORM_FEE`, records `LOCATION_FEE_WAIVER_ENDED` in the audit log and emails the owners.
  They also get an email with the last day when the plan is cancelled or marked past due.
- `dishpatchFeeWaived` on the location's fees says whether the fee is off now.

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

## Sales report figures

Reports read `sales_days`, `sales_day_hours` and `sales_day_items` for days that are over, and the
orders for today and for any day without a usable summary (KAN-186). The orders are always the truth,
so nothing breaks when a summary is missing: the report is only slower. There is nothing to turn on.
The hours are kept by where the orders were placed and how they were paid (KAN-379), the items are not:
a report on one channel or way to pay adds its best sellers up from the orders.

- The `sales-days-nightly` task adds days up at 11:00 UTC, back to two years. The first run after the
  release fills them all in.
- A change to an order of an earlier day marks that day `stale`, and the `sales-day` task adds it up
  again.
- To have days added up again, for example after changing orders with SQL, mark them and wait for the
  night. Reports use the orders until then:

```sql
UPDATE sales_days SET stale = true WHERE location_id = '<location id>' AND day >= '<first day>';
```

- Before old orders are ever removed from `orders`, their days must have summaries that are not stale,
  and must be older than the two years that are added up again.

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
| `RATE_LIMIT_AUTHENTICATOR` | 10 per 15 minutes | `POST /api/v1/me/authenticator` and below |
| `RATE_LIMIT_PASSKEY_ADD` | 10 per 15 minutes | `POST /api/v1/me/passkeys` and below |
| `RATE_LIMIT_PASSKEY_SIGN_IN` | 20 a minute | `POST /api/v1/auth/passkey` and below |
| `RATE_LIMIT_ACCOUNT_EXPORT` | 5 an hour | `GET /api/v1/me/export` |
| `RATE_LIMIT_ACCOUNT_DELETION` | 5 per 15 minutes | `POST /api/v1/me/deletion` |
| `RATE_LIMIT_EMAIL_CONFIRM` | 10 per 15 minutes | `POST /api/v1/auth/email/confirm` |
| `RATE_LIMIT_EMAIL_VERIFY` | 10 per 15 minutes | `POST /api/v1/auth/email/verify` |
| `RATE_LIMIT_REPRINT` | 20 a minute | reprinting an order |
| `RATE_LIMIT_TEST_PRINT` | 5 a minute | a printer's test page |
| `RATE_LIMIT_SAVED_CARD_SETUP` | 10 an hour | saving a card without an order |
| `RATE_LIMIT_SAVED_CARD_SESSION` | 30 a minute | offering a customer's saved cards at checkout |
| `RATE_LIMIT_DEVICE_PAIR` | 30 an hour | pairing a till or a kitchen screen |
| `RATE_LIMIT_RESTAURANT_LOOKUP_BY_CODE` | 30 an hour | a new device finding its restaurant by a pairing code |
| `RATE_LIMIT_DEVICE_SIGN_IN` | 60 a minute | a paired device getting its next access token |
| `RATE_LIMIT_STAFF_PIN` | 5 an hour | choosing a till PIN |
| `RATE_LIMIT_EMPLOYEE_PIN` | 30 an hour | a manager adding employees with a PIN, and as many changing one |
| `RATE_LIMIT_PROGRAM_REGISTER` | 60 an hour | an outside program registering |
| `RATE_LIMIT_PROGRAM_AUTHORIZE` | 60 a minute | an outside program sending a person to approve it |
| `RATE_LIMIT_PROGRAM_TOKEN` | 300 a minute | an outside program getting tokens, and as many giving them back |
| `RATE_LIMIT_MCP` | 1200 a minute | chat assistants asking at `/mcp`, for each address they call from |
| `RATE_LIMIT_MCP_CONNECTION` | 60 a minute | the tools one connected chat assistant calls for one person |
| `RATE_LIMIT_PRINTER_ADD` | 10 an hour | adding a printer, which prints a claim code on it |
| `RATE_LIMIT_PRINTER_CLAIM_CODE` | 10 an hour | printing a new claim code |
| `RATE_LIMIT_PRINTER_CLAIM` | 20 an hour | typing in a printer's claim code |
| `RATE_LIMIT_PRINTER_BROKER_LOGIN` | 10 an hour | giving a printer a new broker password |
| `RATE_LIMIT_PRINTER_BROKER` | 20 an hour | switching a location to its own printer broker, which tests the connection |
| `RATE_LIMIT_MAIL_ACCOUNT` | 20 an hour | saving a restaurant's own mail account, which tests the connection |
| `RATE_LIMIT_MAIL_ACCOUNT_TEST` | 10 an hour | sending an owner a test email through it |
| `RATE_LIMIT_IMAGE_UPLOAD` | 300 an hour | asking to upload a picture, per person and kind of picture |

- **Where they are counted.** One instance counts requests in its own memory, so a restart starts
  the counts again. Set `RATE_LIMIT_SHARED=true` when a second instance serves the API: both then
  count in the `rate_limit_buckets` table, at the cost of one to three short database writes for
  each API request (KAN-294). The daily address-lookup budgets and the invitation caps are always in
  that table, so a restart doesn't refill them. A changed limit counts from the next request.
- **Real users get 429.** Count them per endpoint from the app's `Request completed` lines
  (`"status":429` with the `route`), and find the client addresses in the reverse proxy's access
  log; the app doesn't log addresses. If many users share one address (a restaurant's network, a
  carrier's NAT), raise that endpoint's limit a step at a time. If the app sees every client with
  the proxy's address, the proxy isn't trusted: fix `TRUSTED_PROXIES`
  ([environments](environments.md#proxy-trust-and-cors)), don't raise limits.
- **Abuse gets through.** Lower the limit for that endpoint. Repeated failed sign-ins already
  bring in the Turnstile check and lock the account for a while. `TURNSTILE_EVERY_SIGN_IN=true` asks
  for the check at every sign-in, once the pages people sign in on send its token
  ([environments](environments.md)).
- Change one setting at a time, run `dc up -d`, and watch the 429 count for a day. The counts live
  in each instance's memory, so a restart starts them fresh.

## Locked-out operator

An operator locks after three wrong passwords or second-step codes, for up to 24 hours, and the
right password does not clear the lock (KAN-248). Another operator who can still sign in unlocks
them: `POST /api/v1/platform/operators/{operatorId}/unlock` with a fully signed-in operator token.
Unlocking clears only the failure count and lock; the password and authenticator stay as they are,
so the operator still signs in with both factors. The unlock is in the platform audit log as
`OPERATOR_UNLOCKED`. Nobody can unlock, disable or reset the password of their own account; a
colleague does it. If the operator lost their authenticator, a colleague resets it with
`DELETE /api/v1/platform/operators/{operatorId}/totp` and the operator enrols again at the next
sign-in. If every operator is locked out, wait for the lock to run out rather than editing the
database: a manual edit leaves no audit entry.
