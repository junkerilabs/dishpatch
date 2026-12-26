# Read replica

Reports and exports can read from a standby of the database, so a long one does not compete with
checkout (KAN-184). It is off until `DATABASE_REPLICA_URL` is set: without it, everything uses the
one database.

## What reads from it

Only methods marked `@ReportTransaction`: the sales report, daily order figures, coupon totals and
the CSV exports of customers, loyalty members, points, redemptions and platform activity. Everything
else, including the lists staff see right after changing something, reads the primary. Writes can't
reach the replica: a report's transaction is read-only, every other transaction uses the primary,
and a standby refuses writes itself.

A new report uses it by carrying `@ReportTransaction` in place of `@Transactional(readOnly = true)`.
Its figures can then be a few seconds old.

## When it falls behind or fails

Each instance measures the lag every `DATABASE_REPLICA_CHECK_INTERVAL` (10s). Reports go back to the
primary while the lag is over `DATABASE_REPLICA_MAX_LAG` (30s), or while the replica can't be
reached, and return to the replica by themselves. The application stays up and healthy either way,
and starts without the replica. The log says when reports switch, and `DishpatchReadReplicaUnused`
alerts after 10 minutes.

When reports already hold all `DATABASE_REPLICA_POOL_MAX_SIZE` connections (5), the next one waits
`DATABASE_POOL_ACQUIRE_TIMEOUT_MS` and then fails. It does not move to the primary, because a rush of
reports is what the replica is there to absorb.

## Turning it on

1. Create a physical (streaming) standby of the same PostgreSQL major version. On DigitalOcean that is
   a read-only node of the cluster. A logical replica does not work: its lag can't be measured this
   way, so reports would keep reading the primary.
2. The standby has the primary's logins, so there is nothing to create. Allow the app's host to reach
   it, and check that its connection limit leaves room for the pool.
3. On the standby, set `max_standby_streaming_delay` to at least the longest report, or
   `hot_standby_feedback = on`. Otherwise PostgreSQL may cancel a report whose rows the primary has
   cleaned up.
4. Set `DATABASE_REPLICA_URL` in `deploy/.env`, with the same TLS options as `DATABASE_URL`, and
   restart the app. The log line `Read replica is keeping up` confirms it.

To turn it off, empty the variable and restart.
