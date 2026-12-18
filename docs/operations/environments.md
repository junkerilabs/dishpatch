# Environments

Staging runs on our own Docker host, the same way the legacy backend is deployed today. The
production host is not chosen yet, so nothing here is tied to one provider: production will run
the same container image with the same Compose file on whichever Docker host is picked, and is
set up only when the launch is approved. The frontend is hosted separately on Vercel.

| Environment | Host | Set up |
|---|---|---|
| Local development | Your machine, `docker-compose.yml` | See the README quick start |
| Staging | Our own Docker host, `deploy/compose.yaml` | Now |
| Production | To be chosen, `deploy/compose.yaml` | Only when the launch is approved |

## Shape

`deploy/compose.yaml` runs two containers:

- **app:** the container image built and scanned in CI (`docs/operations/container-image.md`),
  running the API and worker roles in one process. Limited to 512 MB and half a CPU, non-root,
  read-only file system, no Linux capabilities. Published on the host's loopback interface only.
- **postgres:** PostgreSQL 17 with PostGIS, preloading `pg_stat_statements`. Not published at
  all: only the app container can reach it. Data lives in a named Docker volume.

Logs rotate at 10 MB, five files per container, so they can't fill the disk. Both containers
restart automatically unless stopped by hand. Production starts with the same shape; its sizes
come from the load tests (KAN-194), not guesses.

## Setting up a host

Needs Docker Engine with the Compose plugin, and a TLS reverse proxy already serving the host
(nginx, Caddy, Traefik or similar).

1. Copy `deploy/compose.yaml` and `deploy/.env.example` to a directory on the host, for example
   `/opt/dishpatch/deploy/`.
2. Copy `.env.example` to `.env` in the same directory, fill in every value, then
   `chmod 600 .env`. Use a different database password for each environment.
3. Point the reverse proxy at `127.0.0.1:<APP_PORT>` for the API's domain, with TLS and
   HTTPS-only access. Keep the proxy's request body limit and timeouts in line with the API.
   The API itself caps JSON bodies (`JSON_MAX_DOCUMENT_LENGTH`, 100 KiB), headers (16 KB) and
   uploads (5 MB a file, 10 MB a request). Set the proxy's body limit to 10 MB so uploads still
   fit. Webhook bodies are read as raw bytes and are bounded only by that proxy limit.
4. Start it: `docker compose -f compose.yaml up -d`.

## Deploying a new version

1. Set `APP_IMAGE` in `.env` to the new image digest.
2. `docker compose -f compose.yaml up -d`. Compose replaces the app container and leaves the
   database running.
3. Check `docker compose -f compose.yaml ps` and `docker compose -f compose.yaml logs app`.

The deploy pipeline (KAN-197) automates these steps for staging. Going back to the previous
digest is only safe while no forward-only migration has changed the schema in a way the older
version can't read (see ADR 0009).

## Health checks

The app answers these without credentials. Each returns only a status, never component names,
versions or connection details.

| Path | Answers 200 when | Used by |
|---|---|---|
| `/livez` | the process is working | an orchestrator's restart check, if one is added later |
| `/readyz` | the app has finished starting, is not shutting down and can reach the database | the container health check and any load balancer |
| `/actuator/health` | everything above is up | a quick look by hand |

Otherwise they answer 503. A database outage makes `/readyz` fail but leaves `/livez` up, so the
app is taken out of rotation instead of being restarted while the database is the problem.

`docker compose -f compose.yaml ps` shows the app as `healthy` once `/readyz` answers 200. The
image has no shell or HTTP client, so the check starts a small JVM that calls `/readyz` and exits
0 or 1. Every other actuator endpoint is switched off. Metrics come later, with the observability
stories.

## Database extensions

PostGIS ships in the image, and the server preloads `pg_stat_statements`. Both extensions are
created by the first Flyway migration (KAN-35), so every environment, including Testcontainers,
gets them the same way.

## Configuration checks

The container image runs the `prod` profile. Under it the application refuses to start, before it
opens a database connection or runs a migration, when `DATABASE_URL`, `DATABASE_USERNAME` or
`DATABASE_PASSWORD` is missing or blank, or the password is shorter than 16 characters. Generate
one with `openssl rand -base64 32`. Spring Boot's startup report lists every rejected setting at
once; the log masks the values of secret settings. The API documentation is switched off under
`prod`. Settings added by later stories are validated the same way.

## Secrets

- Secrets live only in `deploy/.env` on the host, readable by its owner. Git ignores it, and it
  is never copied into the repository, tickets or chat.
- Staging uses sandbox Stripe and DoorDash credentials and its own MQTT account and topics. Each
  integration story adds its settings to `deploy/.env.example` when the integration is built.

## Backups

The database volume is ours to back up now that staging doesn't run on a managed database.
KAN-202 sets up and tests the backup and restore, and KAN-203 turns it into a runbook.

## Still to add

- The API's custom domain on the reverse proxy, once the domain is chosen.

## Monthly cost

The hosting budget is under $50 a month for everything until there are paying customers.

| Item | Monthly cost |
|---|---|
| Staging: our own Docker host | To be confirmed |
| Production host | Chosen at launch |
| GitHub Actions and the GitHub container registry | Free for this public repository |
| Grafana Cloud free tier | Free |
| MQTT broker (KAN-205) | Added once its host is chosen |

Update this table whenever a host, a plan or a price changes.
