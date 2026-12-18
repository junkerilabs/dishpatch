# 10. Verify business behaviour with golden scenarios, contract tests and data reconciliation

- **Status:** Accepted; superseded by ADR 0015 for how golden scenarios get their expected values
  and how they are written
- **Date:** 2026-12-18
- **Story:** KAN-29; carried out in KAN-30, KAN-191, KAN-192, KAN-31 and KAN-33

## Context

This backend replaces a legacy TypeScript backend. The goal is a better system, not a copy
([legacy review](../legacy-review.md)): the API, schema, jobs and error model are all being
redesigned, and confirmed legacy bugs are fixed rather than carried over. That leaves one hard
question: how do we show that the money, states, points and times the new backend produces are
the ones the business expects, without porting the legacy code or its bugs?

Comparing whole HTTP responses with the legacy service would tie the new API to the old one,
and running the legacy service in CI would make every build depend on a system we are retiring.
The checks have to compare business outcomes only, and they have to run on their own.

The legacy data import is parked ([ADR 0009](0009-fresh-start-instead-of-side-by-side.md),
KAN-204), so there is no migrated data at go-live. The reconciliation rules are still decided
here, so that a revived import starts from an agreed check instead of inventing one.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Replay recorded legacy HTTP traffic against the new API and diff responses | Wide coverage with little writing | Locks the new API to legacy paths, shapes and errors; needs a legacy instance to record; diffs are noisy |
| Run legacy and new side by side in CI and compare outputs | Always current | CI depends on the system being retired; slow and brittle |
| Captured golden scenarios on business outcomes, run as JUnit tests | Compares only what the business cares about; no legacy at test time; each deviation is recorded with a reason | Scenarios must be captured and classified by hand; coverage is only as wide as the scenarios |
| Unit tests written from reading the legacy code, with no capture | Cheapest | Expected values come from our reading, not from what legacy actually returns, so rounding and ordering mistakes slip through |

## Decision

Three checks prove the new backend. Each compares only what it names.

### 1. Golden business scenarios

A scenario is one business input with its expected outcome, for example a cart with a coupon, a
tip and a delivery fee, and the subtotal, tax, discount, fee, tip and total it must produce.

- **Areas.** Scenarios cover pricing, tax, tips, delivery fees and coupons (KAN-191), and
  loyalty earn and redeem, refunds, order states and business hours (KAN-192).
- **Oracle rule.** For business outcomes only (amounts, states, points and times), the result
  the legacy backend gives for the same input is the default expectation. A scenario may expect
  something else only when the legacy result is a confirmed bug or an intended redesign, and then
  it records why and points to the entry in the business-rules decision log where the product
  owner approved the change. A deviation without that record is not allowed.
- **Capture.** Expected values come from running the legacy code on the scenario's input, never
  from reading it. The capture tool and the fixture format are built in KAN-30: a one-off script
  runs the legacy service against a seeded database with no real customer data. It runs outside
  the build, by hand, against a pinned legacy commit that each fixture records.
- **Classification.** Every rule found while capturing is marked keep, fix (a confirmed bug) or
  question (a doubtful design choice). Fixes and questions go into a business-rules decision log
  in the repository, and the product owner decides each one. A question stays in the log, not in
  a fixture, until it is decided; it then becomes a kept rule or an approved change.
- **Verdicts in fixtures.** Every fixture carries a verdict: `keep` (new must equal legacy),
  `fix` (legacy is a confirmed bug) or `redesign` (the rule changes on purpose). A `fix` or
  `redesign` fixture holds both the legacy value and the expected one, the reason, and the
  decision log entry. A fixture without a verdict, or a deviation without its reason and entry,
  fails the test run.
- **Where they live.** Fixtures are files in the repository under
  `src/test/resources/scenarios/<area>/`, reviewed like code. Money is written as decimal
  strings with their scale (`"12.50"`), times as ISO-8601 with an offset, so no fixture depends
  on floating point or the machine's time zone.
- **How they run.** Each area has one parameterized JUnit test that loads its fixtures and calls
  the domain component for that area directly, such as the pricing component, with an injected
  `Clock`. No HTTP, no legacy service and, where the rule allows, no database. The tests are part
  of `./mvnw verify`, so a broken rule fails the build like any other test.
- **When they start running.** The test for an area is added by the story that builds that area
  (for example pricing in KAN-93), so no scenario test is ever skipped or disabled while its code
  does not exist yet. Scenarios may be captured before then.

### 2. OpenAPI contract tests

The new API is compared with its own published contract, not with the legacy API (KAN-47 and
KAN-31). Tests check that every status code, header and body matches the OpenAPI document, and
CI fails a pull request that breaks the contract on `main` unless it is labelled as an intended
API change.

### 3. Reconciliation of migrated data

This check applies only if the legacy import in KAN-204 is revived. After an import it compares,
per tenant: row counts for each imported entity; the sum of order totals, payments and refunds;
each customer's loyalty balance recomputed from the new ledger against the legacy balance; and
open orders by state. Any difference fails the import run and lists the rows involved. Records
the import deliberately drops or corrects are counted and listed rather than silently excluded.

### Not compared with legacy

API paths, request and response shapes, error formats, status codes, database layout, column
names, job design, scheduling and any other internal behaviour. Each of these is redesigned on
purpose and checked only against its own specification and tests.

## Consequences

- Rounding, ordering and edge cases in money and time are pinned by real legacy outputs instead of
  our reading of the code, and every intended change from legacy is written down with its
  approval.
- CI never needs the legacy backend. Only a person recapturing scenarios does, using the pinned
  commit.
- Capturing and classifying scenarios is manual work, and coverage is only as wide as the
  scenarios captured. KAN-191 and KAN-192 set the minimum per area; new bugs found later add
  scenarios.
- A change to a domain component's Java API changes the area's test adapter, not its fixtures.
- KAN-33 runs the scenarios and contract tests on every pull request and posts a summary of
  passed, failed and corrected scenarios to the checks, so deviations from legacy stay visible.
  Reconciliation runs on demand against an import rehearsal.
- Reversing this decision means dropping the fixtures and writing ordinary unit tests; nothing in
  the production code depends on it.
