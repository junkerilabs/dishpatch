# 13. db-scheduler for side effects and scheduled jobs

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-104 (side effects), KAN-66 (scheduled jobs)

## Context

ADR 0005 planned a hand-written outbox: an events table, a trigger that sends `NOTIFY`, a
dispatcher loop that claims batches with `SELECT ... FOR UPDATE SKIP LOCKED`, retry and
dead-letter states, and PostgreSQL advisory locks for scheduled jobs. Each of those parts is code
to write, test and run. The Dec 18 re-plan asked for a maintained library wherever one covers the
need.

db-scheduler stores tasks in a PostgreSQL table, claims due work with `SELECT ... FOR UPDATE SKIP
LOCKED`, retries through failure handlers, runs recurring tasks once across instances and
exposes Micrometer metrics. Its Spring Boot 4 starter
(`com.github.kagkarlsson:db-scheduler-spring-boot-4-starter`, 17.3.0 on Maven Central, checked
Dec 18, 2026) joins Spring transactions, so a task scheduled inside a business transaction is
written or rolled back with it.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Hand-written outbox and advisory locks (ADR 0005) | No new dependency | A dispatcher, retry, dead-letter and lock code to build and maintain |
| Spring `@Scheduled` with ShedLock, plus a custom outbox | ShedLock is mature for locking | Still leaves the outbox to build; two tools for one kind of work |
| db-scheduler | One library for one-time and recurring tasks, on the same database and transaction | Task data lives in its table format; throughput bounded by the database, ample at this scale |

## Decision

Side effects (emails, kitchen tickets, refunds) are db-scheduler one-time tasks scheduled in the
same transaction as the change. Scheduled jobs are db-scheduler recurring tasks. One scheduler
instance serves both and runs only in the worker role (ADR 0004). No custom outbox table,
dispatcher loop or advisory lock code is written.

This supersedes ADR 0005 for side effects and scheduled jobs. Live order updates (KAN-107) and
cache eviction across instances (ADR 0006) still use PostgreSQL `LISTEN/NOTIFY`, and there is
still no message broker.

## Consequences

- A rolled-back change schedules nothing; delivery is at least once, so every task handler is
  idempotent, keyed by its task instance id.
- Failed tasks retry with backoff and stay recorded as failed, with their error, after the last
  attempt; operators see them and can retry them.
- Queued and failed task counts come from db-scheduler's Micrometer support.
- An integration test on PostgreSQL (Testcontainers) proves the transaction and retry behaviour.
- Reversing it means moving task handlers behind another scheduler; modules only call the task
  scheduling API, so their business code does not change.
