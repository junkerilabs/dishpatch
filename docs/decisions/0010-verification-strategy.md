# 10. Verify business behaviour with golden scenarios, contract tests and data reconciliation

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-29; carried out in KAN-34, KAN-191, KAN-192, KAN-31 and KAN-33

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
| Captured golden scenarios on business outcomes, run as JUnit tests | Compares only what the business cares about; no legacy at test time; each deviation is recorded with a reason | Needs a capture tool and a seeded legacy instance; there is no production traffic or live data to capture from |
| Golden scenarios as plain JUnit parameterized tests, with expected values from the legacy tests and code | Same business-outcome checks with no capture tool; the legacy tests already pin most amounts and states | Expected values come from the legacy tests and our reading, not from a fresh legacy run, so a rule no legacy test covers needs care |

## Decision

Three checks prove the new backend. Each compares only what it names.

### 1. Golden business scenarios

A scenario is one business input with its expected outcome, for example a cart with a coupon, a
tip and a delivery fee, and the subtotal, tax, discount, fee, tip and total it must produce.

- **Areas.** Scenarios cover pricing, tax, tips, delivery fees and coupons (KAN-191), and
  refunds, order states and business hours (KAN-192). Loyalty earn and redeem scenarios move out
  with the deferred loyalty epic (KAN-12).
- **Oracle rule.** For business outcomes only (amounts, states, points and times), the result
  the legacy backend gives for the same input is the default expectation. A scenario may expect
  something else only when the legacy result is a confirmed bug or an intended redesign, and then
  it records why and points to the entry in the business-rules decision log where the product
  owner approved the change. A deviation without that record is not allowed.
- **Source of expected values.** There is no capture tool. Expected values come from the values
  the legacy tests assert and, where no legacy test covers a rule, from the legacy code at the
  pinned commit `4a4a7a74db85da8fa7b82e856b8327274ad956bb`. The
  [legacy test triage](../verification/legacy-test-triage.md) (KAN-34) lists which legacy tests
  feed which area.
- **Classification.** Every rule found in the triage is marked keep, fix (a confirmed bug) or
  question (a doubtful design choice). Fixes and questions go into the
  [business-rules decision log](../verification/business-rules-log.md), and the product owner
  decides each one. A question stays in the log, not in a scenario, until it is decided; it then
  becomes a kept rule or an approved change.
- **Corrected scenarios.** A scenario that expects something other than the legacy result names
  its decision log entry in the test's display name and carries the JUnit tag
  `corrected-expectation`, so the build report lists every deviation from legacy.
- **How they are written.** Each area has plain JUnit 5 `@ParameterizedTest` methods with
  `@CsvSource`, `@CsvFileSource` or `@MethodSource` that call the domain component for that area
  directly, such as the pricing component, with an injected `Clock`. No HTTP, no legacy service
  and, where the rule allows, no database. Money is written as decimal strings with their scale
  (`"12.50"`), times as ISO-8601 with an offset, so no scenario depends on floating point or the
  machine's time zone. The tests are part of `./mvnw verify`, so a broken rule fails the build
  like any other test.
- **When they start running.** The test for an area is added with the code for that area (for
  example pricing in KAN-93), so no scenario test is ever skipped or disabled while its code
  does not exist yet. Scenario rows may be written before then.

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

- Rounding, ordering and edge cases in money and time are pinned by the values the legacy tests
  assert, and every intended change from legacy is written down with its approval.
- CI never needs the legacy backend. Only a person adding scenarios reads the legacy code, at the
  pinned commit.
- Classifying rules is manual work, and coverage is only as wide as the scenarios written. There
  is no minimum count; new bugs found later add scenarios.
- KAN-33 runs the scenarios and contract tests on every pull request and posts a summary of
  passed, failed and corrected scenarios to the checks, so deviations from legacy stay visible.
  Reconciliation runs on demand against an import rehearsal.
- Reversing this decision means writing ordinary unit tests without the decision log; nothing in
  the production code depends on it.

Amended 2026-12-18: this record first had expected values captured by running the legacy service
with a capture tool and a fixture format (KAN-30). The re-plan dropped KAN-30, because there is no
production traffic or live data to capture from. Scenarios are plain JUnit 5 parameterized tests
with expected values from the legacy tests and code, as described above.
