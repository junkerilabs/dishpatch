# Architecture decision records

Each file records one decision: the context, the choice and its consequences. How and when to
write one is described in [CONTRIBUTING](../../CONTRIBUTING.md#architecture-decisions). Start
from the [template](template.md).

| ADR | Decision | Status |
| --- | --- | --- |
| [0001](0001-license.md) | MIT license for the public repository | Accepted |
| [0002](0002-modular-monolith.md) | Modular monolith: modules, boundaries and allowed dependencies | Accepted |
| [0003](0003-spring-boot-4.md) | Spring Boot 4.2 instead of 3.5 | Accepted |
| [0004](0004-api-and-worker-roles.md) | One image with API and worker roles, plus a combined setting | Accepted |
| [0005](0005-postgres-notify-outbox.md) | PostgreSQL outbox with LISTEN/NOTIFY wake-ups instead of polling; no message broker | Superseded in part by 0013 |
| [0006](0006-in-process-cache.md) | In-process Caffeine cache evicted by NOTIFY; no Redis | Accepted |
| [0007](0007-resilience4j.md) | Resilience4j timeouts, retries and circuit breakers for every outbound call | Superseded by 0014 |
| [0008](0008-rate-limits-on-postgres.md) | Rate limiting with Bucket4j on PostgreSQL | Superseded by 0016 |
| [0009](0009-fresh-start-instead-of-side-by-side.md) | Launch fresh instead of running old and new side by side; import parked | Accepted |
| [0010](0010-verification-strategy.md) | Verify business behaviour with golden scenarios, contract tests and data reconciliation | Superseded in part by 0015 |
| [0011](0011-database-conventions.md) | Database conventions: keys, tenancy, types, delete rules and migrations, checked by a schema test | Accepted |
| [0012](0012-api-conventions.md) | REST API conventions: paths, status codes, payloads, errors, paging, concurrency, tenant and deprecation | Accepted |
| [0013](0013-db-scheduler.md) | db-scheduler for side effects and scheduled jobs | Accepted |
| [0014](0014-built-in-timeouts-and-retry.md) | Spring's built-in timeouts and retry for outbound calls; no circuit breaker library | Accepted |
| [0015](0015-golden-scenarios-without-capture.md) | Golden scenarios as plain JUnit parameterized tests, with expected values from the legacy tests and code; no capture tool | Accepted |
| [0016](0016-rate-limits-in-memory.md) | Rate limiting with Bucket4j: requests in memory while there is one instance, daily budgets in PostgreSQL | Accepted |
| [0017](0017-pricing-rounding.md) | One pricing calculator: tax rounded once, half up, total added from rounded parts | Accepted |
| [0018](0018-loyalty-points-ledger.md) | Loyalty points in an append-only ledger with a cached balance, worked out by one pure rules engine | Accepted |
| [0019](0019-stripe-connect-direct-charges.md) | Card payments as Stripe Connect direct charges on each restaurant's account | Accepted |
| [0020](0020-mcp-server.md) | Chat assistants served with Spring AI's MCP server; read-only tools kept by each module | Accepted |
| [0021](0021-card-readers-from-the-server.md) | Stripe card readers at the till driven from the server, with payments that only Stripe's word finishes | Accepted |
