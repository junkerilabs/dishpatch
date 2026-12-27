# Integration databases (container, Aiven and Neon)

The migrations and the database and API integration tests run against PostgreSQL 18 in two places:

| Where | Database | When |
| --- | --- | --- |
| `Build, test and analyze` (`ci.yml`) | A throwaway Testcontainers database per build | Every pull request and every merge |
| `Aiven integration tests` (`integration-db.yml`) | One database for the whole run, the way a deployment runs: a throwaway container for pull requests, a shared hosted server (Aiven or Neon) for `main` | Every pull request, every merge to `main`, and by hand from the Actions tab |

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

## Which code gets a hosted server

A hosted server's secret holds an admin login that can create databases and roles, so it only goes
to code that is already on `main` (KAN-268):

| Run | Database |
| --- | --- |
| A pull request, Dependabot's and forks' included | A throwaway `postgis/postgis` container on the runner, the image `PostgresContainerConfiguration.POSTGIS_IMAGE` names, with the same `create-runtime-login.sh` |
| Started by hand on any branch but `main` | The same container |
| A merge to `main`, or started by hand on `main` | A hosted server, picked as below |

In a container run every step that reads a secret is skipped, and the container's passwords are new
for each run. `IntegrationWorkflowTest` fails if a step that reads a secret could run for a pull
request. A container run takes no server, so it never waits in a server's queue.

## How a hosted run works

1. A small first job picks the server with the fewest unfinished runs, waiting or running, so a run
   doesn't queue behind others while another server is free; ties go by pull request (or run)
   number. Each run records its server as a one-day artifact, `test-database-<server>`, for later
   runs to count. If the other runs can't be read, the number alone picks. A server whose secret
   is missing is left out. The
   secret (`DATABASE_URL`, `NEON_URL` or `SUPABASE_URL`) holds that server's admin connection URI,
   copied from the provider's console. The workflow turns it into the JDBC settings the application
   reads, masks the password and both host names (pooled and direct), and refuses a value that
   holds a line break.
2. It drops the databases and logins that earlier runs left behind when they were killed before
   their last step, but only those of runs GitHub reports as finished.
3. It creates a database named after the run from `template0` and a login for the application
   with `deploy/postgres/create-runtime-login.sh`, the script the Compose files use.
4. `./mvnw verify` runs with `dishpatch.test.external-database=true`, so the tests use that
   database instead of starting a container. Flyway migrates it from empty as the admin login,
   validates the applied migrations, and the application connects as its own login (KAN-209). Some
   tests are left out, as the next section explains.
5. The database and the login are dropped at the end, also when the run fails or is cancelled.

Hosted runs on the same server take turns, because Aiven's free connection limit (20, 3 kept for admins) is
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
`gh workflow run integration-db.yml --ref <branch>`. It uses a container like a pull request run,
tests the branch as it is (not merged with `main`), and its result counts as the check on the
branch's latest commit. Each run has
its own database, so runs never see each other's data. Within a run, the test
contexts share the one database, so only one Spring test context is kept open at a time
(`spring.test.context.cache.maxSize=1`). A second open context would run its own background-task
scheduler on the same task table and could take another context's tasks. One pool of 3 connections
at a time also keeps the run inside Aiven's connection limit.

## Which tests a hosted run leaves out

A hosted run leaves out the tests that check the API's HTTP answers: the `api` and `e2e` packages
and `AuthorizationMatrixIT`. The migrations, the queries, the application login's rights, tenant
isolation, background tasks and live updates are still tested on the hosted server, and coverage is
not measured there. The whole suite runs on PostgreSQL 18 in a container in both checks of every
pull request, and again in `Build, test and analyze` on `main`.

The reason is distance. Every query crosses the network, and GitHub starts each run in a US region
nobody can choose. The same tests on the same server, on Dec 25 and 26, 2026:

| Server | Runner's region | `AuthorizationMatrixIT` | Whole job |
| --- | --- | --- | --- |
| Aiven | `westus` | 0.8 min | 20 min |
| Aiven | `westus3` | 3 min | 51 min |
| Aiven | `centralus` | 6.5 min | stopped at 60 min, over half done |
| Aiven | `eastus` | 10.8 min | stopped at 60 min, a third done |
| Neon | `northcentralus` | 3.2 min | 52 min |
| Neon | `westus` | 11.5 min | stopped at 60 min, a third done |

Aiven answers fastest from the west and both Neon projects from the middle and the east. From the
farthest region the whole suite would need about two and a half hours, and the tests that are left
about 50 minutes at most. To check the times again, compare `Region:` at the top of a job's log
with the times of its test classes.

## Not covered yet

- Hosted runs connect with `sslmode=require`, which encrypts the connection but doesn't check the
  server's certificate. Checking it (`verify-full`) needs each provider's CA certificate stored
  with the workflow.
