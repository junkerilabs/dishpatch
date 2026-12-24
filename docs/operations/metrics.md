# Metrics

The application records metrics with Micrometer and pushes them over OTLP to a hosted metrics
service (KAN-169). It exposes no metrics endpoint of its own, so nothing new is reachable from
outside. Export is off until a service is chosen.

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

Every meter carries `application=dishpatch` and `environment` (from `DEPLOY_ENVIRONMENT`, `local`
by default).

Business meters so far:

| Meter | What it shows |
|---|---|
| `dishpatch.payments.flagged` | Payments flagged for staff (KAN-257): an amount that differs from the order, a dispute, or a payment for an order that was already closed, tagged `outcome=flagged`. The flagged-payments queue (`GET /api/v1/payments/flagged`) lists what is still open. The alert rule comes with metrics export (KAN-169) |
| `dishpatch.abandoned.orders` | What the abandoned-order sweep did with each order it checked (KAN-108), tagged `outcome`: `cancelled`, `recovered` (paid after all, now preparing), `left` (left for staff or a later check, deferred with backoff, KAN-258) and `skipped` (the location's payment provider did not answer) |
| `dishpatch.stripe.events.unknown` | Stripe events naming a payment or refund not stored here (KAN-255), tagged `outcome`: `retry` when the event is this restaurant's own and its task retries it, `ignored` when it can never match here, `dead_letter` when a retried event's task gives up after about two hours. Alert on any `dead_letter`: the event is still `RECEIVED` and its task is kept for a manual retry ([jobs](jobs.md#failed-side-effect-tasks)) |
| `dishpatch.loyalty.adjustment.alerts` | Manual point adjustments worth a look (KAN-261), tagged `kind`: `OWNER_APPROVAL` when a manager's adjustment waits for an owner, `VOLUME` at every tenth adjustment one member of staff makes in 24 hours. The audit log names the staff member |

Features add business meters only where an alert or dashboard needs them. CONTRIBUTING sets the
naming (`dishpatch.<area>.<thing>`) and the rule that tags never hold tenant, user, order or
location ids. The planned ones are orders placed, payments and refunds by outcome, open live
order connections and printer jobs by outcome, each added by the story that builds the feature.

## Latency budgets

Budgets for the p95 of `http.server.requests` at the server, which the load test checks before
go-live and the latency alert will use:

| Route | p95 budget | Why |
|---|---|---|
| `GET /api/v1/locations/{locationId}/menu` | 50 ms cached, 300 ms when rebuilt | The storefront's first call. A cached read runs two small queries; a rebuild after a menu change runs seven, however large the menu (KAN-86) |
| `GET /api/v1/locations/{locationId}/menu/items` | 100 ms | Search as the customer types: the cached menu plus one full-text query |

## Keeping the series count down

Free tiers limit how many series a service holds. Four things keep us inside them:

- Requests are tagged by route template (`/api/v1/orders/{id}`), never by the raw path.
- `management.metrics.web.server.max-uri-tags` (100) and `...client.max-uri-tags` (50) stop new
  route values beyond those caps.
- Histograms are exported as OTLP exponential histograms, one series each, instead of one series
  per bucket.
- Business meters use only tags with a small fixed set of values.

## Turning export on

Any service that accepts OTLP metrics over HTTP works. Picking the service is the owner's
decision. Once one is picked, set these in `deploy/.env` and redeploy:

| Setting | Value |
|---|---|
| `OTLP_METRICS_ENABLED` | `true` |
| `OTLP_METRICS_URL` | The service's OTLP metrics endpoint, ending in `/v1/metrics` |
| `OTLP_METRICS_AUTHORIZATION` | The full `Authorization` header value the service asks for, if any |

Meters are pushed once a minute (`OTLP_METRICS_STEP`). If the service is unreachable the
application keeps working and logs a warning; metrics for that minute are lost.

Locally, run an OpenTelemetry Collector listening on port 4318 and set
`OTLP_METRICS_ENABLED=true` in `.env`.

## Still to do with the chosen service

These wait for the service to be chosen, and stay open on KAN-169:

- dashboards for traffic, errors, latency, the database pool and background tasks, exported as
  JSON into `docs/operations/dashboards/`
- email alerts, each linking to its runbook in [runbooks](runbooks.md) (KAN-203):
  - downtime, error rate and latency budget: [incident triage](runbooks.md#incident-triage)
  - queued task age and failed tasks: [background task backlog](runbooks.md#background-task-backlog)
  - printer failures: [printer or broker outage](runbooks.md#printer-or-broker-outage)
  - flagged payments: [Stripe Connect](runbooks.md#stripe-connect)
- an uptime check on `/readyz`
