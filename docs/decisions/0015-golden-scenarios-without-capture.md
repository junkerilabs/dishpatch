# 15. Golden scenarios as plain JUnit parameterized tests, with no capture tool

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-34; carried out in KAN-191, KAN-192 and KAN-33

## Context

ADR 0010 has the golden scenarios' expected values captured by running the legacy service on
each scenario's input, with a capture tool and a fixture format built in KAN-30. The Dec 18
re-plan dropped KAN-30: there is no production traffic or live data to capture from, and a seeded
legacy instance would be built only to produce values the legacy tests already assert. The
legacy test triage (KAN-34) found which legacy tests pin which business rules. The re-plan also
deferred loyalty (KAN-12) until after go-live, so its scenarios leave KAN-192.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Keep the capture tool and fixture files (ADR 0010) | Expected values come from a fresh legacy run | A tool, a fixture format and a seeded legacy instance, for values the legacy tests already pin |
| Plain JUnit 5 parameterized tests, with expected values from the legacy tests and code | No tool or fixture format; JUnit's own sources hold the rows | A rule that no legacy test covers is read from the code, so it needs care and review |

## Decision

Golden scenarios are plain JUnit 5 `@ParameterizedTest` methods with `@CsvSource`,
`@CsvFileSource` or `@MethodSource`. Everything else in ADR 0010 still applies: the oracle rule,
the business-rules decision log, the areas, calling the domain component directly with an
injected `Clock`, money as decimal strings with their scale, and adding each area's test with the
code for that area.

- **Source of expected values.** The values the legacy tests assert, as listed in the
  [legacy test triage](../verification/legacy-test-triage.md). Where no legacy test covers a rule,
  the legacy code at commit `4a4a7a74db85da8fa7b82e856b8327274ad956bb`, read and reviewed in the
  pull request.
- **Corrected scenarios.** A scenario that expects a business outcome other than the legacy one
  names its approved [decision log](../verification/business-rules-log.md) entry in its display
  name and carries `@Tag("corrected-expectation")`, so CI reports every deviation from legacy as
  its own group (KAN-33).
- **Areas.** Pricing, tax, tips, delivery fees and coupons (KAN-191); refunds, order states and
  business hours (KAN-192). Loyalty scenarios move to the loyalty epic (KAN-12). There is no
  minimum count per area.

## Consequences

- No capture tool, fixture format or legacy instance is built or kept.
- A wrong reading of legacy code can slip into an expected value where no legacy test covers the
  rule; reviewers check those rows against the code at the pinned commit.
- Reversing this means building the capture tool from ADR 0010; the scenario rows stay valid as
  inputs.
