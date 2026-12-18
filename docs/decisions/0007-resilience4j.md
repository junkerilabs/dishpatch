# 7. Resilience4j for every outbound call

- **Status:** Superseded by ADR 0014
- **Date:** 2026-12-18
- **Story:** KAN-152

## Context

The backend calls Stripe, DoorDash Drive, Google Maps, Cloudinary, SMTP servers and MQTT brokers.
The legacy backend uses a hand-written circuit breaker utility and makes some calls without
timeouts, and its stale-order sweep calls the payment provider once per order in sequence.

## Decision

Every outbound call goes through a typed client with a connect and read timeout and a
Resilience4j circuit breaker per provider. Retries apply only to safe or idempotent calls, with
exponential backoff and jitter. Breaker states and call outcomes are exported as metrics. The
hand-written breaker is not carried over.

## Consequences

- Provider outages fail fast instead of tying up threads.
- Slow work moves to the worker role (ADR 0004), so a breaker opening does not block checkouts.
- Configuration lives in typed properties, with defaults tested.
