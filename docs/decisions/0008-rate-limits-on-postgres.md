# 8. Rate limiting with Bucket4j on PostgreSQL

- **Status:** Superseded by ADR 0016
- **Date:** 2026-12-18
- **Story:** KAN-65

## Context

Sign-in, password reset, token endpoints and public forms need per-account and per-IP limits
that hold across several API instances. A limiter kept in memory resets on every restart and
lets each instance allow the full limit.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| In-memory counters | No dependencies | Not shared across instances; lost on restart |
| Redis-backed limiter | Fast, common | Adds Redis, which ADR 0006 keeps out |
| Bucket4j with its PostgreSQL backend | Shared, persistent, token-bucket algorithm; uses the existing database | One small write per limited request |

## Decision

Use Bucket4j with buckets stored in PostgreSQL. Limited responses return 429 with `RateLimit`
and `Retry-After` headers. A cleanup job removes expired buckets.

## Consequences

- Limits apply across instances and survive restarts.
- Only the endpoints that need limits pay the extra write; ordinary reads are not limited this way.
