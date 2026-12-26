# 4. One image, API and worker roles

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-174 (role setting), KAN-168 (image)

## Context

In the legacy backend, scheduled jobs, the outbox loop and the live-event relay all run inside
the process that serves HTTP requests. Background work competes with requests for threads,
connections and memory, and a slow job can delay checkouts. Splitting into separate services
would fix that but add deployments, network calls and distributed failure modes that one team
does not need (ADR 0002).

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Everything in one process, as today | Simplest to run | Background work slows requests; cannot scale the two kinds of work separately |
| Separate services for API and background work | Independent scaling | Two codebases or builds, shared-database coupling anyway, more to deploy |
| One image, role chosen by configuration | One build and one artifact; each role scales and restarts on its own | Role-specific beans must be switched on and off correctly |

## Decision

Build one container image. A role setting selects what a process runs:

- `api`: HTTP endpoints, webhooks and server-sent events.
- `worker`: the outbox dispatcher, scheduled jobs and slow provider calls.
- A combined setting runs both in one process, for local development and small deployments
  such as staging on a single 512 MB instance.

## Consequences

- Scheduled jobs and the outbox dispatcher must be safe with several worker instances; they use
  PostgreSQL advisory locks and `SELECT ... FOR UPDATE SKIP LOCKED` (ADR 0005).
- A startup test per role proves each role loads only its own beans (KAN-174).
- Health groups and metrics are tagged by role.
- Reversing it means removing the role switch; nothing else depends on it.

## Update (KAN-174)

The role is a Spring profile, `api` or `worker`; with neither, one process does both, as staging and
production run today. Two details differ from the plan:

- The worker listens on no API port (`server.port=-1`) and serves only its health, on a management
  port. `spring.main.web-application-type=none` would also take away the health endpoint the
  container's check calls.
- db-scheduler's `SKIP LOCKED` claims replaced the outbox dispatcher and advisory locks (ADR 0013).
  The API role keeps the scheduler unstarted, because requests schedule tasks through it.
