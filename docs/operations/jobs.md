# Background jobs

Scheduled jobs and side-effect tasks run on [db-scheduler](https://github.com/kagkarlsson/db-scheduler)
17.3.0 ([ADR 0013](../decisions/0013-db-scheduler.md)). How to write a task is in
[CONTRIBUTING](../../CONTRIBUTING.md#background-jobs); this page is for running them.

## Where tasks live

Every task, recurring or one-time, is a row in `scheduled_tasks` (migration V40). Instances poll
the table every 10 seconds and claim due rows with `SELECT ... FOR UPDATE SKIP LOCKED`, so each
task runs on one instance at a time. A task scheduled for now also starts at once on the instance
that scheduled it: outside a transaction when it is scheduled, inside one as soon as that commits
(`StartAfterCommit`), because its row cannot be seen before. A row being run is `picked`, with the
instance in `picked_by` and a heartbeat in `last_heartbeat`; if that instance dies, another one
runs the task again once the heartbeat is stale.

A recurring task keeps one row: after each run its `execution_time` moves to the next run and
`last_success` or `last_failure` is set. A one-time task's row is deleted once it succeeds.

Useful queries:

```sql
-- Tasks that are due but not running: anything old here means the scheduler is not keeping up.
SELECT task_name, count(*), min(execution_time)
FROM scheduled_tasks
WHERE NOT picked AND execution_time < now()
GROUP BY task_name;

-- Tasks that keep failing.
SELECT task_name, task_instance, consecutive_failures, last_failure
FROM scheduled_tasks
WHERE consecutive_failures > 0
ORDER BY consecutive_failures DESC;
```

## Failed side-effect tasks

Side-effect tasks (emails, print jobs, refunds) use `SideEffectRetries.retryThenKeep()`. A failed
run is retried 8 times, 30 seconds after the first failure and twice as long after each next one,
about two hours in all. After that the task is kept, not deleted: its `execution_time` is moved to
`9999-01-01` and `consecutive_failures` holds the number of attempts. The last error is logged at
`ERROR` as `Task failed after all retries and is kept for a manual retry`, with `task`,
`taskInstance` and the request id of the request that scheduled it. Earlier failures are logged
at `WARN` by db-scheduler.

```sql
-- Tasks waiting for a manual retry.
SELECT task_name, task_instance, consecutive_failures, last_failure
FROM scheduled_tasks
WHERE execution_time = '9999-01-01T00:00:00Z';

-- Run one again now, once the cause is fixed. It gets one attempt; if that fails it is kept again.
-- The execution_time condition releases only a kept task, never new work stored since under the
-- same instance id.
UPDATE scheduled_tasks SET execution_time = now()
WHERE task_name = '...' AND task_instance = '...' AND NOT picked
  AND execution_time = '9999-01-01T00:00:00Z';
```

In code, `SchedulerClient.reschedule(TaskInstanceId.of(name, id), Instant.now())` also runs it
again, but it is not the same retry: it resets `consecutive_failures` and clears `last_failure`,
so the task gets the full 8 retries again. It does not check that the row is still the kept task.
No admin screen exists for this yet; until one is built it is an operator task.

### Stripe events

A Stripe event that names a payment or refund of this restaurant not stored yet makes its
`payment-stripe-event` task fail on purpose, so it follows the retries above until the record
commits (KAN-255). If it is still unknown after the last retry, `dishpatch.stripe.events.unknown`
counts `outcome="dead_letter"` and the event stays `RECEIVED` in `integration_events`. Find the
cause (usually a payment or refund created outside this application), then run the kept task
again as above; its `task_instance` is the event's `id`.

An event whose payload cannot be read is not retried, since no retry can fix it: it is marked
`FAILED` in `integration_events` at once and counts as `outcome="unreadable"`, which raises the same
alert (KAN-278). Compare the event in Stripe's Dashboard with what `StripeEvents` reads, usually
after a change of the API version of the webhook endpoint.

`stripe-event-retention` runs every night at 03:45 UTC and empties the payload of events finished
more than `dishpatch.stripe-events.retention` ago (90 days by default), in batches of 1,000 up to
100,000 a night. The event row stays. Payloads are already reduced to the fields the handlers read
when they arrive (KAN-260); events stored before that change keep their full payload until this
job empties them, and production holds none.

### Contact messages

`contact-message-retention` runs every night at 04:00 UTC and deletes what guests wrote from the
contact page more than `CONTACT_MESSAGE_RETENTION` ago (90 days by default), in batches of 1,000 up
to 100,000 a night (KAN-314). The location's email copy is the restaurant's own and stays.

### Automatic offer emails

`marketing-automatic-email-plan` looks every 15 minutes at each restaurant that switched on an
automatic email (KAN-515). Once a day, between 10:00 and 13:00 by the clock of its oldest open
location, it writes the day's guests into `automatic_email_sends` and schedules one
`marketing-automatic-email` task each, a second apart. `automatic_email_runs` takes each day once,
and the sends take each guest's occasion once, so running it again sends nothing twice. A morning
the server missed is made up the next day.

Each task checks again right before it sends: an email that was switched off, a guest who stopped
the offers, and a win-back to somebody who ordered meanwhile end as `DROPPED`. A task that keeps
failing is kept as described above, and its `task_instance` is the send's `id`; its guest's code
stays the same on every try. `marketing-offer-reminder` reminds of a code three days before it ends.

To see a day's work:

```sql
SELECT kind, status, count(*) FROM automatic_email_sends
WHERE planned_at > now() - interval '1 day' GROUP BY kind, status;
```

### Archiving old records

`record-archive` runs every night at 04:30 UTC and moves nothing until a period is set. See
[archive.md](archive.md) (KAN-188).

## Settings

They are under `db-scheduler` in `application.yml`; any of them can be overridden with an
environment variable such as `DB_SCHEDULER_THREADS`.

| Setting | Value | Why |
|---|---|---|
| `threads` | 4 | Tasks running at once per instance, each on a virtual thread. Each may hold a database connection, so it stays well below `DATABASE_POOL_MAX_SIZE`. |
| `polling-strategy` | `lock-and-fetch` | Claims rows with `SKIP LOCKED`. |
| `polling-interval` | 10s | Longest a due task waits when it was not started at once. |
| `shutdown-max-wait` | 15s | Running tasks get 15s on shutdown, are interrupted, and get 15s more: `SHUTDOWN_TIMEOUT` in all. |

Every instance runs the scheduler, except those with the API role ([running the API and the worker
apart](environments.md#running-the-api-and-the-worker-apart)): they only store tasks. A worker polls
every 2 seconds, because an API process cannot wake it.

## Logs

Each finished run logs one `Job run finished` line with `task`, `taskInstance`, `outcome`
(`OK` or `FAILED`) and `durationMs`. A failure's exception is logged separately by db-scheduler.
A job that processes items also logs an `items` count under the same task name.

Lines from a task for one tenant carry `tenantId`, and lines from a task scheduled during a
request carry that request's `requestId`. A job that runs for every tenant logs `Tenant job
failed for one tenant; continuing with the next` at `ERROR`, with `job`, the failed tenant's
`tenantId` and the exception, for each tenant that failed, then one `Tenant job finished` line
with `succeeded` and `failed` counts. A task for one tenant whose data has no tenant fails with `has no tenant id`; that is a
programming error in the code that scheduled it.

## Metrics and alerts

db-scheduler registers these Micrometer metrics, tagged with `task`. They reach the monitoring
system once metrics export is set up (KAN-169), which also adds the alerts below.

| Metric | Meaning |
|---|---|
| `dbscheduler_task_completions{result="ok"\|"failed"}` | Finished runs |
| `dbscheduler_task_duration` | Run time |
| `dbscheduler_task_last_run_timestamp_seconds` | When the task last finished |
| `dbscheduler_task_last_run_duration` | How long the last run took |

Alerts to add with KAN-169:

- **Failed job:** `increase(dbscheduler_task_completions_total{result="failed"}[15m]) > 0`.
  Runbook: [background task backlog](runbooks.md#background-task-backlog).
- **Stripe event given up on:** `increase(dishpatch_stripe_events_unknown_total{outcome=~"dead_letter|unreadable"}[15m]) > 0`
  (KAN-255, KAN-278). Runbook: [Stripe webhook failures and replays](runbooks.md#stripe-webhook-failures-and-replays).
- **Overdue job:** `time() - dbscheduler_task_last_run_timestamp_seconds` above twice the task's
  interval, per recurring task. Runbook: [background task backlog](runbooks.md#background-task-backlog). The "due but not running" query above catches the same thing from
  the database.
