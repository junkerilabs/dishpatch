# Integration database (Aiven)

The migrations and the database and API integration tests run against two PostgreSQL 18 servers:

| Where | Database | When |
| --- | --- | --- |
| `Build, test and analyze` (`ci.yml`) | A throwaway Testcontainers database per build | Every pull request and every merge |
| `Aiven integration tests` (`integration-db.yml`) | The shared Aiven server, a new empty database per run | Every pull request, every merge to `main`, and by hand from the Actions tab |

Both use the major version in `PostgresContainerConfiguration.POSTGRES_MAJOR`; the Compose files
for local development and deployment use the same image (`ComposeImagesTest` checks it), and
`DishpatchApplicationIT` fails when a server runs another one. Aiven picks the minor version and the
PostGIS version; each run writes them, with the encoding, collation, time zone and connection
limit, to its job summary.

## How a run works

1. The `DATABASE_URL` secret holds the admin service URI exactly as the Aiven console shows it
   (the `postgres://` form, with the login, host, port, database and `sslmode=require`). The
   workflow turns it into the JDBC settings the application reads and masks the password and host.
2. It creates a database named after the run from `template0` and a login for the application
   with `deploy/postgres/create-runtime-login.sh`, the script the Compose files use.
3. `./mvnw verify` runs with `dishpatch.test.external-database=true`, so the tests use that
   database instead of starting a container. Flyway migrates it from empty as the admin login,
   validates the applied migrations, and the application connects as its own login (KAN-209).
4. The database and the login are dropped at the end, also when the run fails or is cancelled.

Pull request runs take turns: only one runs at a time across all pull requests, and a running one is
never cancelled. Runs for `main` take turns in a queue of their own, so they never wait behind a pull
request run. Waiting runs queue in order, up to 100 per queue (`queue: max`), so no pull request is
left with a cancelled required check because a newer run came in behind it.

To run the check again for a pull request without pushing, start the workflow by hand on its branch:
Actions tab, **Aiven integration**, **Run workflow**, or
`gh workflow run integration-db.yml --ref <branch>`. It joins the same queue as pull request runs,
tests the branch as it is (not merged with `main`), and its result counts as the check on the
branch's latest commit. Each run has
its own database, so a `main` run and a pull request run can overlap safely. Within a run, the test
contexts share the one database, so only one Spring test context is kept open at a time
(`spring.test.context.cache.maxSize=1`). A second open context would run its own background-task
scheduler on the same task table and could take another context's tasks. One pool of 3 connections
at a time also keeps the run inside the free plan's connection limit.

## Not covered yet

- A run that is killed before its last step leaves its `ci_<run id>_<attempt>` database behind.
  Drop such databases from the Aiven console when they show up.
