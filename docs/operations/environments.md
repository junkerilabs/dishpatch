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
4. Start it: `docker compose -f compose.yaml up -d`.

## Deploying a new version

1. Set `APP_IMAGE` in `.env` to the new image digest.
2. `docker compose -f compose.yaml up -d`. Compose replaces the app container and leaves the
   database running.
3. Check `docker compose -f compose.yaml ps` and `docker compose -f compose.yaml logs app`.

The deploy pipeline (KAN-197) automates these steps for staging. Going back to the previous
digest is only safe while no forward-only migration has changed the schema in a way the older
version can't read (see ADR 0009).

## Database extensions

PostGIS ships in the image, and the server preloads `pg_stat_statements`. Both extensions are
created by the first Flyway migration (KAN-35), so every environment, including Testcontainers,
gets them the same way.

## Configuration checks

The container image runs the `prod` profile. Before anything else starts, the application checks
its configuration and refuses to start, listing every problem at once, when:

- `DATABASE_URL`, `DATABASE_USERNAME` or `DATABASE_PASSWORD` is missing or blank. Under `prod`
  they have no development defaults.
- `DATABASE_PASSWORD` is shorter than 16 characters or a value copied from an example file.
  Generate one with `openssl rand -base64 32`.
- The OpenAPI document or its browser UI is switched on.
- A profile other than `local`, `test` or `prod` is active, or more than one of them.

Nothing touches the database before these checks pass, so a misconfigured deploy never runs a
migration. Typed settings added by later stories are validated the same way at startup.

## Secrets

- Secrets live only in `deploy/.env` on the host, readable by its owner. Git ignores it, and it
  is never copied into the repository, tickets or chat.
- Staging uses sandbox Stripe and DoorDash credentials and its own MQTT account and topics. Each
  integration story adds its settings to `deploy/.env.example` when the integration is built.

## Backups

The database volume is ours to back up now that staging doesn't run on a managed database.
KAN-202 sets up and tests the backup and restore, and KAN-203 turns it into a runbook.

## Still to add

- A container health check for the app, once the readiness endpoint exists (KAN-41). The base
  image has no shell or HTTP client, so the check mechanism is decided with that endpoint.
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
