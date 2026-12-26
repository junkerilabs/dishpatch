# 5. PostgreSQL for the outbox, wake-ups and locks, with no message broker

- **Status:** Superseded by ADR 0013 for side effects and scheduled jobs; `LISTEN/NOTIFY` for live
  updates still applies
- **Date:** 2026-12-18
- **Story:** KAN-104 (outbox), KAN-107 (live events), KAN-66 (scheduler)

## Context

Side effects of a change (emails, kitchen tickets, delivery dispatch, loyalty awards, live
updates) must happen exactly when the change commits and never when it rolls back. The legacy
backend polls its outbox table every second and polls an events table to relay live updates,
which costs queries when idle and adds delay when busy.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Poll tables on a timer, as today | Simple | Constant queries, up to a polling interval of delay |
| Message broker (Kafka, RabbitMQ, Redis streams) | Built for queues | Another system to run, secure, back up and monitor; still needs an outbox to be transactional |
| PostgreSQL outbox with LISTEN/NOTIFY wake-ups | Same transaction and backups as the data; near-instant wake-up; no new infrastructure | Throughput bounded by the database, ample at this scale |

## Decision

Write outbox events in the same transaction as the change. A trigger sends `NOTIFY` when an event
is written, which wakes the worker's dispatcher at once; a slow poll stays only as a safety net.
Workers claim batches with `SELECT ... FOR UPDATE SKIP LOCKED`. Live order updates use `NOTIFY`
to reach every API instance, and scheduled jobs take PostgreSQL advisory locks. The legacy
polled events table is not carried over.

## Consequences

- Delivery is at least once, so every handler is idempotent.
- Failed events retry with backoff and end in a dead-letter state that can be replayed.
- Moving to a broker later only changes the dispatcher, because modules publish through the
  outbox.

## Update (KAN-107, 2026-12-26)

Live order updates are built on this. `LiveUpdates` sends one small JSON message on the channel
`live_updates` in the transaction that changes the order, so nothing is told of a change that rolled
back. Each instance listens on one connection of its own, outside the pool and opened with its first
stream, and passes messages on as server-sent events. PostgreSQL does not keep notifications: a client
that connects again gets the orders that changed since its last event, read from `orders.updated_at`,
and a broken listening connection ends the streams so that every client does. `LISTEN` needs a
session, so `DATABASE_URL` must not go through a transaction-mode pooler.
