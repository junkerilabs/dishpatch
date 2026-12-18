# 6. In-process Caffeine cache, no Redis

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-90

## Context

A few reads are frequent and rarely change: public menus, location settings, tenant lookups. The
legacy backend has an optional Redis cache that is switched off by default and an in-memory map
for tenants with no eviction across instances.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Redis | Shared across instances | Another paid service to run and secure, a network hop per read |
| No cache | Nothing to invalidate | Repeated identical queries on hot public endpoints |
| Caffeine in each instance, evicted by PostgreSQL NOTIFY | Fast, free, no new infrastructure | Each instance holds its own copy; eviction depends on NOTIFY |

## Decision

Use Caffeine caches inside each instance for hot, rarely changing reads. A change publishes a
`NOTIFY` so every instance evicts the key, and a short expiry is the safety net if a message is
missed. Public read endpoints also use HTTP caching headers.

## Consequences

- No Redis in any environment. Revisit only if measured load shows the database cannot keep up.
- Cached values must be safe to be briefly stale up to the expiry time.
