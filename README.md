# dishpatch

[![CI](https://github.com/junkerilabs/dishpatch/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/junkerilabs/dishpatch/actions/workflows/ci.yml)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=junkerilabs_dishpatch&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=junkerilabs_dishpatch)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Backend for multi-tenant restaurant online ordering: menus, orders, payments, loyalty,
receipt printing and delivery integrations.

> **Status:** early development. The build, quality tooling and application skeleton are in
> place; features are being implemented against the project backlog.

## Tech stack

The database, hosting and integration choices are finalized in the technical blueprint;
the table below lists the current plan.

| Area | Choice |
| --- | --- |
| Language | Java 21 |
| Framework | Spring Boot 4.2 (Spring Framework 7, Spring MVC on virtual threads) |
| Build | Maven, through the included wrapper (`./mvnw`) |
| Database | PostgreSQL 18 with PostGIS, Flyway migrations (see `docs/operations/integration-database.md`) |
| Testing | JUnit Jupiter 6, AssertJ, Mockito, Testcontainers 2, ArchUnit |
| Code quality | Spotless (google-java-format), Checkstyle (Google Java Style), Error Prone, ArchUnit, JaCoCo, SonarCloud, DeepSource, CodePeel, PR-Agent |
| CI | GitHub Actions |

## Getting started

### Prerequisites

- JDK 21 (Eclipse Temurin recommended). The wrapper runs on the JDK that `JAVA_HOME` points to,
  or on `java` from the `PATH`; if `java -version` shows an older release, point `JAVA_HOME` at
  JDK 21 first (on macOS: `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`).
- Docker with Compose v2, for the local services and for integration tests (Testcontainers)

Maven does not need to be installed; the wrapper downloads the pinned version.

### Quick start

```bash
cp .env.example .env          # then replace every change-me value and SECRETS_KEYSET (below)
docker compose up -d --wait   # PostgreSQL 18 + PostGIS, Mailpit, Mosquitto 2
./mvnw spring-boot:run -Dspring-boot.run.profiles=local
```

The `local` profile reads `.env`, Flyway migrates the database on startup, and the service
listens on <http://localhost:8080>.

`SECRETS_KEYSET` is the key that encrypts stored secrets, and the app does not start without a
real one. Make a local key with the Python 3 one-liner in
[secret encryption](docs/operations/secret-encryption.md#make-a-key-set) and paste the printed
line after `SECRETS_KEYSET=` in `.env`, without quotes. Never reuse it for another environment.

If an image download fails while `docker compose up` runs (for example a timeout pulling
Mailpit), run `docker compose pull` and start again; it is a local Docker network problem, not a
setting in this repository.

#### A second copy on the same machine

The Compose project is named `dishpatch`, so `docker compose up` from a second clone would
replace the first clone's containers, and its ports would clash. Give the second clone its own
project name, ports and database address in its `.env` before starting it:

```bash
COMPOSE_PROJECT_NAME=dishpatch2
POSTGRES_PORT=5433
DATABASE_URL=jdbc:postgresql://localhost:5433/dishpatch
MAIL_SMTP_PORT=1026
MAIL_UI_PORT=8026
MQTT_PORT=1884
```

Then start the app on another port:
`./mvnw spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.arguments=--server.port=8081`.

| Service | Address | Notes |
| --- | --- | --- |
| API | <http://localhost:8080> | Every endpoint is denied until it is built and opened |
| API docs | <http://localhost:8080/swagger-ui.html> | Set `API_DOCS_ENABLED=true` in `.env` |
| PostgreSQL | `localhost:5432` | Credentials from `.env` |
| Mailpit | <http://localhost:8025> | Catches all outgoing email; SMTP on port 1025 |
| Mosquitto | `localhost:1883` | MQTT 3.1.1, no anonymous access, worker login from `.env` |

All ports are bound to localhost. `docker compose down` stops the services; add `-v` to delete
their data.

### Demo data

The `seed` profile adds a demo restaurant on startup and keeps the service running: tenant `demo`
(send `X-Tenant: demo`), location `main` with a two-category menu, and one user per role:
`owner@demo.example`, `manager@demo.example` and `staff@demo.example` (both at `main`), and
`customer@demo.example`. Each account gets `DISHPATCH_SEED_PASSWORD` from `.env` when it is first
made. Data already there is kept, so the profile can stay on, and an account from an earlier run
keeps the password it was made with. It refuses to run with `prod`.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=local,seed
```

### Moving a local database from PostgreSQL 17

Local PostgreSQL moved from 17 to 18 on Dec 19, 2026. Version 18 can't open a 17 data directory, so
it starts on a new, empty volume (`postgres18-data`) and leaves the old one (`postgres-data`) as it
was. If the local data doesn't matter, run `docker compose up -d --wait` and let Flyway build the
schema on the next start. To keep it, move it once:

```bash
# 1. While PostgreSQL 17 still runs (before pulling this change), dump the database.
docker compose exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > dishpatch-pg17.dump
docker compose down
# 2. After pulling, start PostgreSQL 18. It creates the app login from .env, as on any new volume.
docker compose up -d --wait postgres
# 3. Restore the dump into the new database.
docker compose exec -T postgres sh -c 'pg_restore -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner' < dishpatch-pg17.dump
# 4. Once the app runs against it, delete the old volume and the dump.
docker volume rm dishpatch_postgres-data && rm dishpatch-pg17.dump
```

### Build and test

```bash
./mvnw verify
```

This checks formatting, runs Checkstyle and Error Prone, runs the tests and enforces the coverage floor
(80% lines and 70% branches overall, and 90% lines in the pricing, payment, loyalty and
order domain packages). Integration tests start their own PostgreSQL container, so they do not
need `docker compose`. Reports are written to `target/site/jacoco/` (HTML and `jacoco.xml`).
The build also starts the application against a test database and writes its OpenAPI
document to `docs/api/openapi.json`. To run the application that way yourself, without
`docker compose`, use `./mvnw spring-boot:test-run`.

### Format code

```bash
./mvnw spotless:apply
```

### Configuration

Every supported environment variable is listed, without real values, in
[`.env.example`](.env.example). `.env` and `application-local.yml` are ignored by Git. Never
commit credentials.

## Container image

```sh
docker build -t dishpatch:local .
```

The image runs as a non-root user and works with a read-only root filesystem. See
[docs/operations/container-image.md](docs/operations/container-image.md) for how to run it,
memory settings, reproducible builds and vulnerability scanning.

## Environments

Staging runs the same image on our own Docker host with `deploy/compose.yaml`; production will
run it the same way once its host is chosen. See
[docs/operations/environments.md](docs/operations/environments.md) for setup, deploys, secrets
and cost.

### First platform operator

A new environment has no platform operator. Create the first one once with the
`create-operator` profile; the password is read from a file (such as a mounted secret) or typed at
the prompt, never from the command line:

```sh
docker run --rm -it --env-file .env \
  -e SPRING_PROFILES_ACTIVE=prod,create-operator \
  -e DISHPATCH_OPERATOR_SETUP_EMAIL=ops@example.com \
  -e DISHPATCH_OPERATOR_SETUP_NAME="Platform Ops" \
  dishpatch:local
```

Add `-e DISHPATCH_OPERATOR_SETUP_PASSWORD_FILE=/run/secrets/operator_password` with the file
mounted to skip the prompt.

It refuses when an operator already exists; set `DISHPATCH_OPERATOR_SETUP_FORCE=true` to add
another. The new account is recorded in the platform audit log.

Once an administrator can sign in, they add everyone else through
`POST /api/v1/platform/operators` (KAN-321): the new operator gets a one-time link by email and
chooses their own password, so nobody else knows it. It needs `OPERATOR_INVITATION_URL`.

Operators have one of three roles (KAN-242): `SUPPORT` reads tenants, members and billing
settings; `BILLING` also changes plans, fees and processing rates; `ADMIN` also manages tenants,
owner invitations, members' roles and other operators' authenticators. The first operator is
`ADMIN`; a later one is `SUPPORT` unless `DISHPATCH_OPERATOR_SETUP_ROLE` says otherwise. Give each
person the lowest role their job needs.

### Reset an operator's authenticator (break-glass)

When an operator lost both their authenticator app and their recovery codes and no other operator
can reset it, run the `reset-operator-authenticator` profile on the host. It removes the
operator's authenticator and recovery codes, ends their sessions, clears their lockout, records
`OPERATOR_TOTP_RESET_BREAK_GLASS` in the platform audit log, alerts the admin operators and stops:

```sh
docker run --rm --env-file .env \
  -e SPRING_PROFILES_ACTIVE=prod,reset-operator-authenticator \
  -e DISHPATCH_OPERATOR_RESET_EMAIL=ops@example.com \
  dishpatch:local
```

An unknown email stops it with an error and changes nothing. Until the operator sets up a new
authenticator, their password alone sets one up, so they sign in and do it straight away. See
[the runbook](docs/operations/runbooks.md#operator-authenticator-rollout-and-recovery).

## Project layout

```
src/main/java/dev/manish/dishpatch   application code, packaged by feature
src/test/java/dev/manish/dishpatch   unit tests (*Test) and integration tests (*IT)
config/checkstyle                    Checkstyle rules and suppressions
deploy                               Compose file and settings template for staging and production
docker                               configuration for the local services in docker-compose.yml
load-tests                           Gatling load tests and their one-command runner (docs/operations/performance.md)
docs/decisions                       architecture decision records
docs/legacy-review.md                what the legacy review found and which story fixes it
docs/operations                      runbooks: environments, branch protection, container image, scanning, tokens, performance
Dockerfile                           production container image
.github/workflows                    CI pipeline
```

## Quality gates

Every pull request must pass the `Build, test and analyze` and `Build and scan container image`
CI jobs and the SonarCloud quality gate before it can be squash-merged into `main`. DeepSource reviews pull requests and scans for
secrets, and CodePeel, with PR-Agent as backup, adds advisory review comments. See [CONTRIBUTING.md](CONTRIBUTING.md#code-quality-tools) for which tool owns which check.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) for coding standards, package layout, testing
expectations and the commit and pull request process.

## Security

Please do not report security vulnerabilities in public issues. Use GitHub's private
vulnerability reporting under the repository's **Security** tab.

## License

Released under the [MIT License](LICENSE).
