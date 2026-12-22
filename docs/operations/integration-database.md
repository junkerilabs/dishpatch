# Integration databases (Aiven and Neon)

The migrations and the database and API integration tests run against PostgreSQL 18 in two places:

| Where | Database | When |
| --- | --- | --- |
| `Build, test and analyze` (`ci.yml`) | A throwaway Testcontainers database per build | Every pull request and every merge |
| `Aiven integration tests` (`integration-db.yml`) | A shared hosted server (Aiven or Neon), a new empty database per run | Every pull request, every merge to `main`, and by hand from the Actions tab |

Both use the major version in `PostgresContainerConfiguration.POSTGRES_MAJOR`; the Compose files
for local development and deployment use the same image (`ComposeImagesTest` checks it), and
`DishpatchApplicationIT` fails when a server runs another one. The providers pick the minor version
and the PostGIS version; each run writes them, with which server it used, the encoding, collation,
time zone and connection limit, to its job summary. The check keeps its first name, `Aiven
integration tests`, because the main ruleset requires it by that name.

| Server | Secret | Checked on Dec 20, 2026 |
| --- | --- | --- |
| Aiven (free plan) | `DATABASE_URL` | PostgreSQL 18.7, PostGIS 3.6.4, 20 connections (3 kept for admins) |
| Neon | `NEON_URL` | PostgreSQL 18.7, PostGIS 3.6.4, direct connection |
| Neon, second project | `SUPABASE_URL` | PostgreSQL 18.7, PostGIS 3.6.4, direct connection (the secret kept the name it had when it held a Supabase database) |

Each secret's login must be able to create databases and roles. Runs connect directly, never
through a transaction pooler, because Flyway's lock and the tests need a session of their own: when
a Neon secret holds Neon's pooled connection string, the workflow drops `-pooler` from the host, which
Neon documents as the difference between its pooled and direct strings.

On Neon, PostGIS's own `spatial_ref_sys` table belongs to Neon's admin role, so the migrations
can't grant the application login write access to it. The application only reads it (coordinate
conversions look systems up there), so `RuntimeLoginIT` checks writes on the tables the migrations
create and checks separately that the application login can read `spatial_ref_sys`.

## How a run works

1. A small first job picks the server with the fewest unfinished runs, waiting or running, so a run
   doesn't queue behind others while another server is free; ties go by pull request (or run)
   number. Each run records its server as a one-day artifact, `test-database-<server>`, for later
   runs to count. If the other runs can't be read, the number alone picks. A server whose secret
   is missing is left out. The
   secret (`DATABASE_URL`, `NEON_URL` or `SUPABASE_URL`) holds that server's admin connection URI,
   copied from the provider's console. The workflow turns it into the JDBC settings the application
   reads and masks the password and host.
2. It creates a database named after the run from `template0` and a login for the application
   with `deploy/postgres/create-runtime-login.sh`, the script the Compose files use.
3. `./mvnw verify` runs with `dishpatch.test.external-database=true`, so the tests use that
   database instead of starting a container. Flyway migrates it from empty as the admin login,
   validates the applied migrations, and the application connects as its own login (KAN-209).
4. The database and the login are dropped at the end, also when the run fails or is cancelled.

Runs on the same server take turns, because Aiven's free connection limit (20, 3 kept for admins) is
too small for two runs at once; runs on different servers go at the same time, so up to three run
at once. Another pull request's run never cancels one, and waiting runs queue in order, up to 100
per server (`queue: max`), so no pull request is left with a cancelled required check because a
newer run came in behind it. A new commit on the same pull request does cancel that pull request's
older run, waiting or running, since only the newest commit's result counts.

A pull request that changes only Markdown files outside `src/` takes no server: the test job is
skipped, which counts as passed for the required check. If the changed files can't be listed, the
tests run.

To run the check again for a pull request without pushing, start the workflow by hand on its branch:
Actions tab, **Aiven integration**, **Run workflow**, or
`gh workflow run integration-db.yml --ref <branch>`. It joins its server's queue like a pull request run,
tests the branch as it is (not merged with `main`), and its result counts as the check on the
branch's latest commit. Each run has
its own database, so runs never see each other's data. Within a run, the test
contexts share the one database, so only one Spring test context is kept open at a time
(`spring.test.context.cache.maxSize=1`). A second open context would run its own background-task
scheduler on the same task table and could take another context's tasks. One pool of 3 connections
at a time also keeps the run inside Aiven's connection limit.

## Not covered yet

- A run that is killed before its last step leaves its `ci_<run id>_<attempt>` database behind.
  Drop such databases from the Aiven or Neon console when they show up.
