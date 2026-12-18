# 14. Spring's built-in timeouts and retry for outbound calls

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-61 (email), KAN-110 (Stripe), KAN-147 (Google Maps)

## Context

ADR 0007 chose Resilience4j for timeouts, retries and a circuit breaker per provider. The Dec 18
re-plan dropped that story (KAN-152). Resilience4j's latest release is 2.4.0 from March 2026
(checked on Maven Central, Dec 18, 2026). Spring Framework 7.1, managed by Spring Boot 4.2, has
`@Retryable`, `@ConcurrencyLimit` and `@EnableResilientMethods` in spring-context, and Spring
Boot sets connect and read timeouts on `RestClient` through `spring.http.client.*`. No go-live
story needs a circuit breaker.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Resilience4j (ADR 0007) | Circuit breakers and bulkheads | A dependency and configuration for features no go-live story needs |
| Spring Cloud Circuit Breaker | Abstraction over breaker libraries | Still needs a breaker library underneath; adds the Spring Cloud release train |
| Spring Framework and Spring Boot built-ins | Already on the classpath; covers timeouts, retry and concurrency limits | No circuit breaker |

## Decision

Every outbound client sets connect and read timeouts: HTTP calls through `RestClient` and
`spring.http.client.*`, and clients that do not use `RestClient` through their own settings
(SMTP through `spring.mail.properties`, the Stripe SDK through `StripeClient.builder()`, MQTT
through its connection options). Calls that are safe to repeat (reads, or writes with an
idempotency key) use Spring's `@Retryable` with backoff, unless the client has its own safe
retries, as the Stripe SDK does; `@ConcurrencyLimit` caps parallel calls where a provider needs
it. No circuit breaker library is added; one is added only when a real need shows up, through a
new ADR.

This supersedes ADR 0007.

## Consequences

- Provider calls cannot hang a thread past their timeout.
- Slow provider work runs in the worker role (ADR 0004) as db-scheduler tasks (ADR 0013), so a
  failing provider does not block checkout requests.
- Each client story tests its timeout and retry behaviour against a stubbed provider.
- Adding a circuit breaker later is local to the affected client.
