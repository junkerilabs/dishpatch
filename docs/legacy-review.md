# Legacy review findings and modernization decisions

This backend replaces an existing TypeScript backend. That code was reviewed before the backlog
was written. This page lists what the review found, which story addresses each finding, and
which business rules are kept or dropped, so every story builds on the same decisions.

The goal is a better backend, not a line-by-line port: business behaviour is kept, while the
schema, API, security, performance and tests are improved, and confirmed legacy bugs are fixed
rather than carried over. Before go-live, KAN-172 checks every item here as fixed, dropped or
deferred.

## Findings

| Finding in the legacy backend | What the new backend does | Story |
| --- | --- | --- |
| Oversized services: order logic sits in one very large service, and loyalty is spread over six services | Business areas are modules with enforced boundaries ([ADR 0002](decisions/0002-modular-monolith.md)); pricing is one component, the order lifecycle a state machine, loyalty one domain service | KAN-17, KAN-93, KAN-98, KAN-121 |
| Background jobs, the outbox loop and the live-event relay run inside the API process | API and worker roles from one image ([ADR 0004](decisions/0004-api-and-worker-roles.md)) | KAN-174, KAN-168 |
| The outbox and live events are polled from tables every second | Side effects are db-scheduler tasks written in the business transaction ([ADR 0013](decisions/0013-db-scheduler.md)); live updates use PostgreSQL LISTEN/NOTIFY ([ADR 0005](decisions/0005-postgres-notify-outbox.md)) | KAN-104, KAN-107 |
| The tenant header is optional in some setups, with a fallback tenant | The tenant is resolved and required on every request and checked against the token; persistence filters by tenant automatically | KAN-50, KAN-51, KAN-52, KAN-54; database row-level security in KAN-181 (future) |
| One signing key is shared by two token audiences (tenant users and platform operators) | Separate keys per audience, with the audience checked on every token | KAN-55, KAN-155; asymmetric keys in KAN-183 (future) |
| Most list queries have no limit or pagination | Standard pagination with a maximum page size on every list endpoint | KAN-38 |
| The stale-order sweep calls the payment provider once per order, one after another | Payment webhooks decide the outcome; a bounded verification job checks only orders with no webhook result | KAN-108, KAN-112, KAN-115 |
| Uploads are checked only by the file type the client declares | Direct signed uploads limited by folder, format and size; files are checked by their content | KAN-82 |
| Several migrations repair schema drift after the fact | Forward-only Flyway migrations with Hibernate validating the schema at startup | KAN-35 |
| Many columns use database ENUM types; two location columns use floating point | Text columns with `CHECK` constraints; locations stored as geography | KAN-35, KAN-73, KAN-79 |
| Delete rules are inconsistent and cascade into financial records | Orders, payments, refunds and ledgers use `ON DELETE RESTRICT`, with cascades only for true child rows; loyalty uses an append-only ledger | KAN-35, KAN-92, KAN-120 |
| Money arithmetic in places converts to floating point | `BigDecimal` everywhere, one pricing component, explicit rounding, golden scenarios | KAN-93, KAN-116, KAN-191 |
| A hand-written circuit breaker, and some outbound calls without timeouts | Connect and read timeouts on every client, with Spring's built-in retry for safe calls ([ADR 0014](decisions/0014-built-in-timeouts-and-retry.md)) | KAN-61, KAN-110, KAN-147 |
| An optional Redis cache (off by default) and an in-memory tenant cache that other instances never evict | In-process Caffeine cache evicted across instances ([ADR 0006](decisions/0006-in-process-cache.md)) | None: KAN-90 was dropped in the re-plan; a story adds a Spring Cache only where it needs one |
| A "closed for today" flag cleared by a job every 15 minutes | A `closed_until` time; no reset job | KAN-81 |
| No audit trail of sensitive actions | Security audit log and an operator view | KAN-176, KAN-163 |
| Provider keys set per environment rather than per location | Per-location encrypted settings with key rotation | KAN-143, KAN-145 |

Improvements that are not needed for go-live are in the future improvements epic, KAN-180.
Nothing in the go-live plan depends on it.

## Already good, kept

- Refresh and password reset tokens are stored hashed (KAN-60, KAN-62).
- CORS uses an allow-list (KAN-44) and request bodies have a size limit (KAN-45).
- Placing an order loads menu items and modifiers in batches rather than one query each
  (KAN-193).

## Business rules

Rules are captured from the legacy code as scenarios in KAN-191 and KAN-192, and each one is
classified as keep, fix or question. Changes and open questions go to the product owner for
approval before they are built, and are recorded in the
[business-rules decision log](verification/business-rules-log.md). The legacy tests are triaged
in [legacy test triage](verification/legacy-test-triage.md).

### Kept

- Order numbers come from a per-location sequence with a location prefix (KAN-94).
- Tax is calculated per order and rounded to the cent (rounding mode confirmed by scenarios).
- Loyalty points are the amount paid times the points-per-dollar rate, rounded down (KAN-123).
- Coupon usage limits per coupon and per customer (KAN-103).
- Business hours and holidays per location, including closing early for the day (KAN-75, KAN-81).
- Order confirmation and status emails, with per-location email settings and an optional
  per-location SMTP server (KAN-105, KAN-106, KAN-61).
- Orders left unpaid are cancelled by a scheduled job (KAN-108); nightly loyalty processing
  (KAN-132); nightly cleanup of expired data (KAN-67).
- Kitchen tickets follow the verified cloud printer protocol over MQTT (KAN-134 to KAN-141).

### Dropped legacy behaviour

- Polling tables for outbox events and live updates; the polled live-events table.
- The fallback tenant when no tenant is given.
- One signing key for both token audiences.
- Unlimited list responses.
- The "closed for today" reset job.
- The hand-written circuit breaker and the optional Redis cache.
- Floating point in money calculations and in stored locations; database ENUM columns.
- Cascading deletes of financial records.
- Response shapes kept only for the old UI: the API is redesigned for the new UI (KAN-42,
  KAN-47), with camelCase JSON.

### Fixes and open questions

Legacy bugs to fix, deliberate changes and open questions, such as the rounding mode for tax and
what a refund does to coupons and loyalty points, are in the
[business-rules decision log](verification/business-rules-log.md), each with the story that
builds it.
