# Legacy review findings and modernization decisions

This backend replaces an existing TypeScript backend. That code was reviewed before the backlog
was written. This page lists what the review found, which story addresses each finding, and
which business rules are kept or dropped, so every story builds on the same decisions.

The goal is a better backend, not a line-by-line port: business behaviour is kept, while the
schema, API, security, performance and tests are improved, and confirmed legacy bugs are fixed
rather than carried over. Before go-live, KAN-172 checks every item here as fixed, dropped or
deferred.

## Findings

| Finding in the legacy backend | What the new backend does | Story | Outcome at go-live (KAN-172) |
| --- | --- | --- | --- |
| Oversized services: order logic sits in one very large service, and loyalty is spread over six services | Business areas are modules with enforced boundaries ([ADR 0002](decisions/0002-modular-monolith.md)); pricing is one component, the order lifecycle a state machine, loyalty one domain service | KAN-17, KAN-93, KAN-98, KAN-121 | Fixed |
| Background jobs, the outbox loop and the live-event relay run inside the API process | API and worker roles from one image ([ADR 0004](decisions/0004-api-and-worker-roles.md)) | KAN-174, KAN-168 | Deferred: jobs run as cluster-safe db-scheduler tasks inside each instance; the separate worker role is KAN-174 (deferred) |
| The outbox and live events are polled from tables every second | Side effects are db-scheduler tasks written in the business transaction ([ADR 0013](decisions/0013-db-scheduler.md)); live updates use PostgreSQL LISTEN/NOTIFY ([ADR 0005](decisions/0005-postgres-notify-outbox.md)) | KAN-104, KAN-107 | Fixed for side effects (KAN-104); live order events are deferred with KAN-107 |
| The tenant header is optional in some setups, with a fallback tenant | The tenant is resolved and required on every request and checked against the token; persistence filters by tenant automatically | KAN-50, KAN-51, KAN-52, KAN-54; database row-level security in KAN-181 (future) | Fixed; row-level security deferred (KAN-181) |
| One signing key is shared by two token audiences (tenant users and platform operators) | Separate keys per audience, with the audience checked on every token | KAN-55, KAN-155; asymmetric keys in KAN-183 (future) | Fixed; asymmetric keys deferred (KAN-183) |
| Most list queries have no limit or pagination | Standard pagination with a maximum page size on every list endpoint | KAN-38 | Fixed |
| The stale-order sweep calls the payment provider once per order, one after another | Payment webhooks decide the outcome; a bounded verification job checks only orders with no webhook result | KAN-108, KAN-112, KAN-115 | Fixed |
| Uploads are checked only by the file type the client declares | Direct signed uploads limited by folder, format and size; files are checked by their content | KAN-82 | Fixed |
| Several migrations repair schema drift after the fact | Forward-only Flyway migrations with Hibernate validating the schema at startup | KAN-35 | Fixed |
| Many columns use database ENUM types; two location columns use floating point | Text columns with `CHECK` constraints; locations stored as geography | KAN-35, KAN-73, KAN-79 | Fixed |
| Delete rules are inconsistent and cascade into financial records | Orders, payments, refunds and ledgers use `ON DELETE RESTRICT`, with cascades only for true child rows; loyalty uses an append-only ledger | KAN-35, KAN-92, KAN-120 | Fixed: the app archives locations and never deletes them, and financial tables restrict deletes; print and review rows still cascade if a location row is deleted by hand (KAN-292, after launch) |
| Money arithmetic in places converts to floating point | `BigDecimal` everywhere, one pricing component, explicit rounding, golden scenarios | KAN-93, KAN-116, KAN-191 | Fixed |
| A hand-written circuit breaker, and some outbound calls without timeouts | Connect and read timeouts on every client, with Spring's built-in retry for safe calls ([ADR 0014](decisions/0014-built-in-timeouts-and-retry.md)) | KAN-61, KAN-110, KAN-147 | Fixed |
| An optional Redis cache (off by default) and an in-memory tenant cache that other instances never evict | In-process Caffeine cache evicted across instances ([ADR 0006](decisions/0006-in-process-cache.md)) | None: KAN-90 was dropped in the re-plan; a story adds a Spring Cache only where it needs one | Dropped: no shared cache at go-live (KAN-90 dropped) |
| A "closed for today" flag cleared by a job every 15 minutes | A `closed_until` time; no reset job | KAN-81 | Fixed |
| No audit trail of sensitive actions | Security audit log and an operator view | KAN-176, KAN-163 | Fixed: audit log (KAN-176); the operator view (KAN-163) was dropped |
| Provider keys set per environment rather than per location | Per-location encrypted settings with key rotation | KAN-143, KAN-145 | Fixed for Stripe and SMTP (KAN-143); integration endpoints deferred (KAN-145) |

Improvements that are not needed for go-live are in the future improvements epic, KAN-180.
Nothing in the go-live plan depends on it.

Outcomes were checked on 2026-12-22 against each story's Jira status and the code on `main`:
15 fixed (six of them with a smaller part deferred, dropped or left for after launch), 1 deferred
and 1 dropped. Issues found in the new code by the code review of
2026-12-22 are not legacy findings; they are tracked as their own stories (KAN-241 to KAN-292).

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
  per-location SMTP server (KAN-105, KAN-106, KAN-61). KAN-105 and KAN-106 were in review on
  2026-12-22.
- Orders left unpaid are cancelled by a scheduled job (KAN-108); nightly loyalty processing
  (KAN-132); nightly cleanup of expired data. KAN-67 was dropped in the re-plan: each module
  cleans up its own expired data instead (for example `identity-expired-token-cleanup` and
  `location-geocode-cleanup`).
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

## Outcomes of the legacy bugs and questions (KAN-172)

Every entry in the [business-rules decision log](verification/business-rules-log.md) has a
decision from the product owner, and its story was checked in Jira on 2026-12-22.

| Entry | Outcome | Story |
| --- | --- | --- |
| BR-001 Location list ignores the city and state filters | Fixed: the list has no such filter until a screen needs one | KAN-74 |
| BR-002 Menu for an unknown location is empty | Fixed: `404` | KAN-86 |
| BR-003 Password rules | Fixed: 8 characters minimum, 72 bytes maximum, leaked passwords refused | KAN-56, KAN-58, KAN-62 |
| BR-004 A bad token lifetime silently becomes 15 minutes | Fixed: a bad setting stops startup | KAN-55 |
| BR-005 Sign-up accepts a role and ignores it | Fixed: unknown fields are refused | KAN-58 |
| BR-006 Any manager can pay for any order | Fixed; saved payment methods deferred (KAN-113) | KAN-111, KAN-119 |
| BR-007 Managers see orders at other locations | Fixed; the live feed is deferred with KAN-107 | KAN-97, KAN-98, KAN-68 |
| BR-008 A missing time zone means New York | Fixed: the zone is required | KAN-73, KAN-75 |
| BR-009 No hours means always open | Fixed: no hours means closed | KAN-75 |
| BR-010 Categories with no location | Kept: brand-wide categories | KAN-85 |
| BR-011 Percentage coupons round down | Kept | KAN-100, KAN-191 |
| BR-012 HTML stripped from free text | Fixed: text is saved as typed and escaped where shown | KAN-40, KAN-61, KAN-135 |
| BR-013 Tax rounding | Fixed: tax rounded once, half up, and the total added from rounded parts | KAN-93, KAN-191 |
| BR-014 Coupon use after a refund | Kept: a cancel or full refund gives the use back | KAN-103, KAN-116 |
| BR-015 Loyalty points after a partial refund | Fixed: any refund takes back all points earned (decided 2026-12-21) | KAN-124 |
| BR-016 Sign-in while the bot check is down | Kept: refused | KAN-59 |
| BR-017 Tax charged before the coupon | Fixed: tax after the store's coupon | KAN-93, KAN-100, KAN-191 |
| BR-018 Prices never include tax | Kept | KAN-93, KAN-191 |
| BR-019 Tips with fractions of a cent | Fixed: refused with `400` | KAN-93, KAN-95, KAN-191 |
| BR-020 Hours after midnight | Fixed: they belong to the day they started | KAN-75, KAN-192 |
| BR-021 Closing at midnight opens nearly all day | Fixed: 00:00 means the end of the day | KAN-75, KAN-192 |
| BR-022 Closed for today uses the server's date | Fixed: the location's own date | KAN-75, KAN-192 |
| BR-023 Staff can move an unpaid online order forward | Fixed: it can only wait or be cancelled | KAN-98, KAN-112, KAN-192 |

## Changed on purpose: notes for the UI team and support

These behave differently from the legacy app on purpose. Support can point to this list when a
restaurant or a customer notices a difference.

**Ordering and checkout**

- A day with no opening hours is closed, and a location with no hours takes no orders.
- Hours that run past midnight count for the day they started, and a close time of 00:00 means
  the end of that day.
- "Closed for today" ends at midnight in the location's own time zone.
- Tax is charged on the subtotal after the store's own coupon, so totals with a coupon are a
  little lower than in the legacy app.
- A tip with more than two decimals is refused.
- An online order that is not paid cannot be confirmed or prepared; staff can only wait or
  cancel it.
- A menu for an unknown or closed location answers "not found" instead of an empty menu.
- The location list takes no city or state filter. The legacy app accepted those filters but
  ignored them; a filter is added when a screen needs one.
- Customers' text (names, notes, instructions) is kept exactly as typed.

**Accounts and staff**

- Passwords need at least 8 characters, and passwords known from data breaches are refused.
  The legacy character-type rules are gone.
- Managers see and act on orders only at the locations they manage.
- A customer can pay only for their own order, and a manager or owner can take a payment only
  for orders at the locations they run. A staff member's own saved card is never attached.

**Loyalty and coupons**

- Any refund, partial or full, takes back all the points that order earned; points already spent
  become points owed.
- A cancelled or fully refunded order gives its coupon use back; a partial refund does not.

**Not in the first release**

- Live order updates pushed to screens (KAN-107) and saved cards (KAN-113) are deferred; staff
  screens load the order list instead.
- The API was redesigned for the new UI: JSON uses camelCase, and lists are paginated.

## Sign-off

Prepared on 2026-12-22 for KAN-172. The product owner's review and sign-off is the last
acceptance criterion and is recorded on the Jira card.
