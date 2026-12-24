# Backup and restore

A restore must be known to work, and its time measured, before launch (KAN-202). This page is
the policy and the restore runbook. Production uses the database host's own backups; nothing here
is a custom backup tool.

## Production: DigitalOcean Managed PostgreSQL

The owner chose a DigitalOcean managed PostgreSQL cluster for production (Dec 21, 2026; not yet
created). Per DigitalOcean's documentation, checked Dec 21, 2026:

- a full backup runs automatically once a day, at a time DigitalOcean picks, without downtime;
- write-ahead logs are kept, so the cluster can be restored to any point in the previous seven
  days (point-in-time recovery);
- a restore always creates a new cluster; the original is left as it was.

So the possible data loss is the time between the last write-ahead log shipped and the failure,
normally seconds, and anything older than seven days can't be recovered. Check that the cluster
offers PostgreSQL 18 before creating it.

Two things are ours to do on top:

- **Before every production migration**, take a logical export, so a migration that goes wrong
  can be undone without picking a point in time (see "Logical export" below). Keep the last five.
- **Every month after launch**, repeat the restore drill below and record the result.

## Staging: the database container

Staging runs PostgreSQL in `deploy/compose.yaml`, with its data in a Docker volume. Staging data
can be recreated, so it gets a daily logical export kept for seven days, not point-in-time
recovery. Add this line to the staging host's crontab (`crontab -e` as the deploy user), with the
deploy directory's real path:

```bash
15 3 * * * cd /opt/dishpatch/deploy && docker compose -f compose.yaml exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > backups/dishpatch-$(date +\%F).dump && find backups -name 'dishpatch-*.dump' -mtime +7 -delete
```

Create `backups/` first with `mkdir -m 700 backups`. The exports hold customer data: keep them on
the host only, readable by the deploy user.

## Logical export

From any machine that can reach the database, with the schema owner's connection string in
`DATABASE_ADMIN_URL` (from the secret store, never typed into a ticket or chat):

```bash
docker run --rm -e DATABASE_ADMIN_URL postgres:18 \
  sh -c 'pg_dump "$DATABASE_ADMIN_URL" -Fc' > dishpatch-$(date +%F-%H%M).dump
```

The `postgres:18` image matches the server's major version, which `pg_dump` needs. Managed
clusters require TLS, so the connection string ends in `?sslmode=require`. The file is in
PostgreSQL's custom format: compressed, and restorable table by table.

## Restore runbook

Use this for a real restore and for the drill. Write down the times as you go, in the drill
record below.

1. **Pick the point to restore to.** For data that was damaged, the last moment before the damage
   (from the application's logs or the audit events). For a lost cluster, the latest point.
2. **Restore into a new database.**
   - Production: in the DigitalOcean control panel open the cluster, choose Actions, then Restore
     from backup, choose the point in time, and restore to a new cluster. Add the application's
     login to the new cluster if it is missing (environments.md, "Database logins").
   - From a logical export: create an empty database, then
     `docker run --rm -i -e TARGET_URL postgres:18 sh -c 'pg_restore -d "$TARGET_URL" --exit-on-error' < dishpatch-<date>.dump`,
     with the schema owner's connection string for the new database in `TARGET_URL`.
3. **Check the data.** Run `deploy/postgres/row-counts.sql` against the restored database, and
   against the original if it is still readable, and compare:
   `psql "$URL" -tA --no-psqlrc -f deploy/postgres/row-counts.sql > counts.txt`. Rows written after
   the restore point are expected to be missing; anything else missing is a failed restore.
4. **Switch the application.** Set `DATABASE_URL` (and the migration login, if it changed) in
   `deploy/.env` to the restored database and run `docker compose -f compose.yaml up -d`. Flyway
   validates the schema at startup and stops the application if the history doesn't match.
5. **Check the service.** `/readyz` answers 200, the location list and a signed-in staff page load,
   and the application log shows no database errors.
6. **Keep the old database** until the restored one has run for a day, then delete it.

## Drill record

Restore time runs from step 2 starting to step 5 passing. The data loss window is the time
between the restore point and the newest row the original had.

| Date | Environment | Source | Data size | Restore time | Data loss window | Result |
|---|---|---|---|---|---|---|
| Dec 21, 2026 | Local load-test stack | Logical export of a seeded database | 192 KB export | pg_restore 0.6 s; application switched and ready in 61 s | none (export taken with the database quiet) | Row counts matched; the application served all 20 seeded locations from the restored database |
| Dec 24, 2026 | Staging (the owner's Linux server) | Logical export of staging's live database, restored into a second, new database | 460,623-byte export | pg_restore 3.0 s; by design, staging's application stayed on its own database and no second application was started | not measured: the export was taken from the live database, so writes made after it started are not in the copy; only the restore's fidelity was checked | 89 tables and 8,659 rows identical, Flyway at version 571 in both; staging's own database was left as it was |

The first row only proves the procedure: the data is tiny. The staging row restores real staging data but stops before switching the service; whether a drill must switch the service to the restored database is still the owner's call (KAN-202). Each [launch rehearsal](launch-rehearsal.md)
also restores staging from its export and times it there. The production-sized drill runs on the
managed cluster once it exists, before launch, and its row goes here.
