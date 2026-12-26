# 16. Rate limiting with Bucket4j in memory while there is one instance

- **Status:** Accepted
- **Date:** 2026-12-19
- **Story:** KAN-65

## Context

ADR 0008 chose Bucket4j with buckets stored in PostgreSQL, so limits would hold across several
API instances and survive restarts. The Dec 18 re-plan settled that go-live runs one instance and
rewrote KAN-65 to keep buckets in memory. A table, its cleanup job and a database write on every
limited request buy nothing while there is only one instance. Bucket4j's latest release is 8.23.0
(checked on Maven Central, Dec 18, 2026).

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Bucket4j on PostgreSQL (ADR 0008) | Shared across instances; survives restarts | A table, a cleanup job and a write per limited request, for an instance count of one |
| Bucket4j in memory, buckets in a Caffeine cache | No table or job; idle buckets expire by themselves; Caffeine is managed by the Spring Boot BOM | Limits reset on restart and are per instance |
| A limiter written by hand | None | Reinvents Bucket4j |

## Decision

One servlet filter, `RateLimitFilter`, applies the policies under `dishpatch.rate-limit` to
requests by method and path. Each policy keeps a token bucket per client IP and, for a signed-in
caller, one per user, held by `bucket4j_jdk17-core` in a Caffeine cache that drops buckets idle
longer than the policy's period. The client IP is Tomcat's, set from trusted proxy headers only
(`TRUSTED_PROXIES`). A refused request gets 429 problem details with a `Retry-After` header.

## Consequences

- Limits reset when the instance restarts, and a second instance would allow the full limit
  again. Before a second API instance is added, move the buckets to Bucket4j's PostgreSQL proxy
  manager (`bucket4j_jdk17-postgresql`); the policies and the filter stay as they are.
- New limited endpoints need only a policy in configuration.
- ADR 0008 is superseded.

## Update (KAN-252)

Above the per-endpoint policies, every API call now also takes from one aggregate bucket: the
signed-in user's (`authenticated`), or the client address's for an anonymous call (`global`).
Signed-in staff count per user, so a restaurant's staff behind one shared address do not use up each
other's limit. A request with a bad or expired token is refused before the policies run, so refused
credentials are counted separately, per address (`unauthorized`). Once that is spent, the address's
anonymous requests (such as sign-in attempts) get 429, while requests carrying a token are still
checked as usual, so one device retrying an expired token cannot lock out the other staff.
Invitation emails are capped per restaurant per day and per invitation per hour.

All of these stay in memory, as decided above: go-live runs one instance (Manish, 2026-12-23: shared
limits after launch). Moving every bucket to Bucket4j's PostgreSQL proxy manager is KAN-294, to do
before a second instance is added.

## Update (KAN-294, 2026-12-26)

The buckets can now live in PostgreSQL, through Bucket4j's own proxy manager
(`bucket4j_jdk17-postgresql` 8.23.0, the latest on Maven Central on Dec 26, 2026) with
`SELECT ... FOR UPDATE` on one table, `rate_limit_buckets`. Which limits use it by default follows
from what a restart or a second instance costs, against one short transaction for each use:

| Limits | Kept in | Why |
| --- | --- | --- |
| Daily address-lookup budgets, invitation caps | PostgreSQL, always | They last a day and guard money and mail, so a restart must not refill them. They are used rarely, so the write is not felt |
| Request limits (every policy, `global`, `authenticated`, `unauthorized`) | Memory; PostgreSQL with `RATE_LIMIT_SHARED=true` | Every API request takes from one to three buckets. Most last a minute, so a restart hardly matters, and with one instance the database would add writes and nothing else |

Set `RATE_LIMIT_SHARED=true` together with a second API instance, not before. Policies, answers and
`Retry-After` are the same either way.

- A row's id is the SHA-256 hash of the limit's name, what it counts and the limit itself, so the
  table shows no restaurant, person or address in clear, and a changed limit applies at once. An IPv4
  address could still be found by hashing them all; rows are removed within an hour of their bucket
  being full again, a day at most for the daily ones.
- A bucket is used in a transaction of its own on a second connection. What was taken stays taken
  when the caller's transaction rolls back, as it did in memory.
- Instances compare their own clocks, so hosts need time synchronisation, as Docker hosts have.
