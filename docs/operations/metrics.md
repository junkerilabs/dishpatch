# Metrics

The application records metrics with Micrometer and pushes them over OTLP to Grafana Cloud, the
owner's choice of hosted service (KAN-169, free plan). It exposes no metrics endpoint of its own,
so nothing new is reachable from outside. Export is off in each environment until its settings are
filled in ([setting up Grafana Cloud](#setting-up-grafana-cloud)).

## What is recorded

Spring Boot and the libraries record these without any code of ours:

| Meter | What it shows |
|---|---|
| `http.server.requests` | Every request by method, route template, status and outcome, with a histogram for p95 and p99 latency |
| `http.client.requests` | Outgoing calls (Turnstile, Have I Been Pwned, later Stripe and others) |
| `hikaricp.connections.*` | Database pool: active, idle, pending and the wait for a connection |
| `jvm.*`, `process.*`, `system.*` | Memory, garbage collection, threads, CPU |
| `tomcat.*` | Server threads and connections |
| `dbscheduler_task_*` | Background tasks: completions and failures by task name |

Every meter carries `application=dishpatch`, `environment` (from `DEPLOY_ENVIRONMENT`, `local` by
default) and `role` (`all`, or `api` and `worker` where the two run apart).

Business meters so far:

| Meter | What it shows |
|---|---|
| `dishpatch.payments.flagged` | Payments flagged for staff (KAN-257): an amount that differs from the order, a dispute, or a payment for an order that was already closed, tagged `outcome=flagged`. The flagged-payments queue (`GET /api/v1/payments/flagged`) lists what is still open. `DishpatchPaymentFlagged` alerts on it |
| `dishpatch.abandoned.orders` | What the abandoned-order sweep did with each order it checked (KAN-108), tagged `outcome`: `cancelled`, `recovered` (paid after all, now preparing), `left` (left for staff or a later check, deferred with backoff, KAN-258) and `skipped` (the location's payment provider did not answer) |
| `dishpatch.stripe.events.unknown` | Stripe events naming a payment or refund not stored here (KAN-255), tagged `outcome`: `retry` when the event is this restaurant's own and its task retries it, `ignored` when it can never match here, `dead_letter` when a retried event's task gives up after about two hours, `unreadable` when its payload cannot be read, so it is marked `FAILED` at once (KAN-278). `DishpatchStripeEventDeadLetter` alerts on any `unreadable` or `dead_letter`; after a `dead_letter` the event is still `RECEIVED` and its task is kept for a manual retry ([jobs](jobs.md#failed-side-effect-tasks)) |
| `dishpatch.loyalty.adjustment.alerts` | Manual point adjustments worth a look (KAN-261), tagged `kind`: `OWNER_APPROVAL` when a manager's adjustment waits for an owner, `VOLUME` at every tenth adjustment one member of staff makes in 24 hours. The audit log names the staff member |
| `dishpatch.mcp.calls` | Calls of chat assistants' tools and how long they took (KAN-399), tagged `tool` and `outcome`: `ANSWERED`, `REFUSED`, `FAILED`, or `SLOWED` when a connection was over its limit |
| `dishpatch.orders.live.streams` | Live order streams open on this instance now (KAN-107), out of `LIVE_ORDERS_MAX_STREAMS`. Streams last minutes, so they are left out of `http.server.requests` |

With a read replica configured, `dishpatch.database.replica.lag` is how far behind the primary it was
at the last check and `dishpatch.database.replica.usable` is 1 while reports read from it
([read replica](read-replica.md)). `DishpatchReadReplicaUnused` alerts when they stop using it.

Features add business meters only where an alert or dashboard needs them. CONTRIBUTING sets the
naming (`dishpatch.<area>.<thing>`) and the rule that tags never hold tenant, user, order or
location ids. The planned ones are orders placed, payments and refunds by outcome
and printer jobs by outcome, each added by the story that builds the feature.

## Latency budgets

Budgets for the p95 of `http.server.requests` at the server, which the load test checks before
go-live and the latency alert will use:

| Route | p95 budget | Why |
|---|---|---|
| `GET /api/v1/locations/{locationId}/menu` | 50 ms cached, 300 ms when rebuilt | The storefront's first call. A cached read runs two small queries; a rebuild after a menu change runs seven, however large the menu (KAN-86) |
| `GET /api/v1/locations/{locationId}/menu/items` | 100 ms | Search as the customer types: the cached menu plus one full-text query |

## Keeping the series count down

Grafana Cloud's free plan holds 10,000 active series. Four things keep us inside it:

- Requests are tagged by route template (`/api/v1/orders/{id}`), never by the raw path.
- `management.metrics.web.server.max-uri-tags` (100) and `...client.max-uri-tags` (50) stop new
  route values beyond those caps.
- Request latency is exported as an OTLP exponential histogram, which Grafana Cloud stores as one
  native histogram series instead of one series per bucket.
- Business meters use only tags with a small fixed set of values.

Counted on Dec 24, 2026 from a local load test with all four groups of users against 20 locations
(`load-tests/`, pushing into a local Prometheus with Grafana Cloud's naming): about 720 series for
one environment, of which 26 are request latency histograms. Staging and production together come
to about 1,500, well inside the 10,000. A burst of new routes or task names adds a few series each.

## Names in Grafana Cloud

Grafana Cloud turns each meter's name into a Prometheus name: dots become underscores, the unit is
added (Micrometer sends times in milliseconds) and counters end in `_total`. So
`http.server.requests` is `http_server_requests_milliseconds` (a native histogram: read it with
`histogram_count` and `histogram_quantile`), `dishpatch.payments.flagged` is
`dishpatch_payments_flagged_total` and `hikaricp.connections.pending` stays
`hikaricp_connections_pending`. Every series carries `job="dishpatch"` (the service name) and the
`environment` tag. Business counters appear at their first event, already at 1; the alert rules
allow for that.

## Dashboards and alerts

- `dashboards/dishpatch-overview.json`: the **Dishpatch overview** dashboard, the main one. Rows for
  traffic, errors, latency (with the menu's budget), the database pool, background tasks, payments
  and printers, and the JVM, with an environment picker at the top.
- `alerts/dishpatch.rules.yaml`: the alert rules, each with a severity and a link to its runbook.
  `alerts/printer.rules.yaml` holds the two printer rules, imported paused while printer work is
  paused. `scripts/check-alert-rules.sh` checks both files and runs their unit tests
  (`alerts/dishpatch.rules.test.yaml`) with promtool on every build.

| Alert | Fires when | Runbook |
|---|---|---|
| `DishpatchMetricsStopped` | An environment that sent metrics in the last hour has sent none for 5 minutes | [incident triage](runbooks.md#incident-triage) |
| `DishpatchHighErrorRate` | Over 5% of requests fail with a 5xx for 5 minutes (at 3 or more requests a minute) | [incident triage](runbooks.md#incident-triage) |
| `DishpatchSlowRequests` | The p95 of all requests, health checks left out, is over 1 s for 10 minutes | [incident triage](runbooks.md#incident-triage) |
| `DishpatchSlowMenu` | The menu's p95 is over its 300 ms budget for 10 minutes | [incident triage](runbooks.md#incident-triage) |
| `DishpatchDatabasePoolExhausted` | A request gave up waiting for a database connection | [incident triage](runbooks.md#incident-triage) |
| `DishpatchBackgroundTasksFailing` | A background task failed in the last 15 minutes | [background task backlog](runbooks.md#background-task-backlog) |
| `DishpatchBackgroundTasksStalled` | The 5-minute abandoned-order sweep has not finished for 20 minutes. db-scheduler records no age for queued tasks, so this stands in for it | [background task backlog](runbooks.md#background-task-backlog) |
| `DishpatchPaymentFlagged` | A payment was flagged for staff | [Stripe Connect](runbooks.md#stripe-connect) |
| `DishpatchStripeEventDeadLetter` | A Stripe event's retries ran out, or it could not be read | [Stripe Connect](runbooks.md#stripe-connect) |
| `DishpatchReadReplicaUnused` | A configured read replica has been down or too far behind for 10 minutes; reports read the primary | [read replica](read-replica.md) |
| `DishpatchPrinterBrokerDisconnected` (paused) | The app has not been subscribed to the printer broker for 5 minutes | [printer or broker outage](runbooks.md#printer-or-broker-outage) |
| `DishpatchPrintJobsFailing` (paused) | More than 2 print jobs failed in 15 minutes | [printer or broker outage](runbooks.md#printer-or-broker-outage) |

Downtime itself is caught by the uptime check below, which keeps running when the app cannot send
anything.

## Uptime checks

Grafana Cloud Synthetic Monitoring calls `GET /readyz` from two places and emails when it fails.
They are set up in Grafana (**Testing & synthetics > Synthetics > Checks**), not in this repository:

| Environment | Check | How often | Alerts when | Emails |
|---|---|---|---|---|
| Staging | `dishpatch-staging-readyz`, from North Virginia and Oregon | Every hour (the owner's choice, Dec 24) | 2 of 2 checks fail within 1 hour | The "Synthetic Monitoring email" contact point |
| Production | Set up at launch, the same way | Every minute | To be set at launch | Production's own address, chosen at launch |

The free plan allows 100,000 checks a month. A one-minute check from two places uses about 86,400,
and the hourly staging check about 1,500, so both fit; a second one-minute check would not. Keep
staging hourly once production's check exists.

## Setting up Grafana Cloud

The owner's stack is `cyanmallard1931.grafana.net` (created Dec 24, 2026). Do these once per
environment; staging first. Tokens are typed only into the server's `.env`, never into chat, GitHub
or this repository.

1. **Find the OTLP address.** At grafana.com, open the stack and click **Configure** on the
   **OpenTelemetry** card. Note the **OTLP endpoint** (like
   `https://otlp-gateway-prod-us-east-2.grafana.net/otlp`) and the **Instance ID** (a number). Don't
   use that card's **Generate now** button, which makes a token that can also write logs and traces.
2. **Make a write-only token.** At grafana.com, go to **Administration > Users and access > Cloud
   access policies** and click **Create access policy**. Name it `dishpatch-staging-metrics`, set
   **Realm** to the stack, tick only **metrics: Write**, and create it. On the new policy click
   **Add token**, name it `dishpatch-staging`, and copy the token. The token can only send metrics:
   it can't read anything or change the account.
3. **Put them on the server.** On the staging server, in `/opt/dishpatch/deploy`, build the header
   value without the token reaching the shell history (paste the token at the prompt):

   ```bash
   read -rs -p "Token: " token && printf '\nOTLP_METRICS_AUTHORIZATION=Basic %s\n' \
     "$(printf '%s:%s' 'INSTANCE_ID' "$token" | base64 -w0)" && unset token
   ```

   with `INSTANCE_ID` replaced by the number from step 1. Then set these lines in `.env`, using the
   printed `OTLP_METRICS_AUTHORIZATION` line as it is:

   ```bash
   OTLP_METRICS_ENABLED=true
   OTLP_METRICS_URL=https://otlp-gateway-prod-us-east-2.grafana.net/otlp/v1/metrics
   OTLP_METRICS_AUTHORIZATION=Basic ...
   ```

   `OTLP_METRICS_URL` is the endpoint from step 1 with `/v1/metrics` added. Restart the app:
   `docker compose -f compose.yaml up -d app`. Within two minutes, **Explore** in Grafana shows
   `process_uptime_milliseconds{environment="staging"}`. If not, the app logs a warning naming the
   failed push.
4. **Import the dashboard.** In Grafana, **Dashboards > New > New folder**, name it `Dishpatch`.
   Then **Dashboards > New > Import**, upload `dashboards/dishpatch-overview.json`, pick the
   `Dishpatch` folder and the stack's Prometheus data source (`grafanacloud-<stack>-prom`), and
   import. The **Dishpatch overview** dashboard can be the home page: **Administration > General >
   Default preferences > Home dashboard**.
5. **Import the alert rules.** In Grafana, **Alerting > Alert rules > Import to Grafana-managed
   rules**. Upload `alerts/dishpatch.rules.yaml` as a **Prometheus YAML file**, pick the Prometheus
   data source and the `Dishpatch` folder, and import. Do the same with `alerts/printer.rules.yaml`
   with **Pause imported alerting rules** ticked; unpause them when printer work starts again.
6. **Send alerts by email.** **Alerting > Contact points > Add contact point**: an **Email**
   contact point for each environment's address (the addresses live only in Grafana). Then
   **Alerting > Notification policies**: add a child policy matching `environment = staging` that
   sends to staging's contact point, and later one for `environment = production`. The rules keep
   the `environment` label, so each environment's alerts go to its own address.
7. **Check an alert end to end.** Stop the app on staging for ten minutes
   (`docker compose -f compose.yaml stop app`, then `start app`): `DishpatchMetricsStopped` fires
   and the email arrives, and the uptime check fails on its next run. KAN-169 closes once this has
   been seen against the real account.

Meters are pushed once a minute (`OTLP_METRICS_STEP`). If Grafana Cloud is unreachable the
application keeps working and logs a warning; metrics for that minute are lost.

Locally, any OTLP receiver works: run Prometheus with `--web.enable-otlp-receiver` and set
`OTLP_METRICS_ENABLED=true` and `OTLP_METRICS_URL=http://localhost:9090/api/v1/otlp/v1/metrics` in
`.env`. That is how the dashboard and rules here were checked.
