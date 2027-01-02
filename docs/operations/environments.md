# Environments

Staging runs on our own Docker host, the same way the legacy backend is deployed today, with its
own database container. Production runs the same container image with the same Compose file on a
DigitalOcean Droplet, with a DigitalOcean managed PostgreSQL cluster in place of the database
container (KAN-196). Nothing is bought yet: production is set up only when the launch is approved.
The frontend is hosted separately on Vercel.

| Environment | Host | Database | Set up |
|---|---|---|---|
| Local development | Your machine, `docker-compose.yml` | Container | See the README quick start |
| Staging | Our own Docker host, `deploy/compose.yaml` | Container (`local-db` profile) | Now |
| Production | DigitalOcean Droplet, `deploy/compose.yaml` | DigitalOcean managed PostgreSQL | Only when the launch is approved |

## Shape

`deploy/compose.yaml` runs the app, the database container where the `local-db` profile is on
(staging), the broker where the `printing` profile is on (see "Printer broker"), and Mailpit on
staging (see "Deploy runner"):

- **app:** the container image built and scanned in CI (`docs/operations/container-image.md`),
  running the API and worker roles in one process. Limited by default to 512 MB and one CPU (`APP_MEMORY_LIMIT`, `APP_CPUS`), non-root,
  read-only file system, no Linux capabilities. Published on the host's loopback interface only.
- **postgres:** PostgreSQL 18 with PostGIS, preloading `pg_stat_statements`. Not published at
  all: only the app container can reach it. Data lives in a named Docker volume. Runs only where
  `COMPOSE_PROFILES` includes `local-db`; production uses the managed cluster instead (see
  "Managed database").
- **mailpit (staging only):** catches every email the app sends; its web page is on the host's
  loopback interface, port `MAIL_UI_PORT` (8025).
- **stripe-forward (staging only):** forwards Stripe's test events to the app (see "Staging
  extras").

Logs rotate at 10 MB, five files per container, so they can't fill the disk. Both containers
restart automatically unless stopped by hand. Production starts with the same shape; its sizes
come from the load tests (KAN-194), not guesses.

## Running the API and the worker apart

One process serves requests and runs the background tasks, and that is what staging and production
use. When background work starts to slow requests down, or the two need different sizes, run the
same image twice (KAN-174, ADR 0004):

| `SPRING_PROFILES_ACTIVE` | Serves the API | Runs background tasks | Readiness |
|---|---|---|---|
| `prod` (the default) | Yes | Yes | `GET /readyz` |
| `prod,api` | Yes | No | `GET /readyz` |
| `prod,worker` | No | Yes | `GET /actuator/health/readiness`, which also needs the scheduler running |

- Both processes take the same settings. Always run at least one worker beside an API process:
  without one, emails, refunds and every nightly job wait.
- Several workers are safe: each task is claimed by one (`SKIP LOCKED`).
- The worker serves its health on port 8080 (`WORKER_HEALTH_PORT`) and nothing else. The container's
  health check takes the address as its argument: add
  `http://127.0.0.1:8080/actuator/health/readiness` after the class name.
- Each process opens its own database pool (`DATABASE_POOL_MAX_SIZE`), so size the two together.
- Two processes that serve the API need `RATE_LIMIT_SHARED=true`, or each allows the full rate limit
  ([rate-limit tuning](runbooks.md#rate-limit-tuning)). A worker beside one API process doesn't.
- Every metric carries `role`: `api`, `worker`, or `all` for one process doing both.
- Printing is not split yet: while it is on, keep the roles in one process, because the printers'
  answers reach only the process that sent the job.

`deploy/compose.yaml` has no worker service until one is needed.

## Setting up a host

Needs Docker Engine with the Compose plugin, and a TLS reverse proxy already serving the host
(nginx, Caddy, Traefik or similar).

1. Copy `deploy/compose.yaml`, `deploy/.env.example` and the `deploy/postgres/` folder to a
   directory on the host, for example `/opt/dishpatch/deploy/`.
2. Copy `.env.example` to `.env` in the same directory, fill in every value, then
   `chmod 600 .env`. Use a different database password for each environment.
3. Point the reverse proxy at `127.0.0.1:<APP_PORT>` for the API's domain, with TLS and
   HTTPS-only access. Keep the proxy's request body limit and timeouts in line with the API.
   The proxy must set `X-Forwarded-For` and `X-Forwarded-Proto` and overwrite any copies the
   client sent (see "Proxy trust and CORS" below).
   The API itself caps JSON bodies (`JSON_MAX_DOCUMENT_LENGTH`, 100 KiB), headers (16 KB) and
   uploads (5 MB a file, 8 MB a request). Set the proxy's body limit to 8 MB so uploads still
   fit. Webhook bodies are read as raw bytes and are bounded only by that proxy limit.
   Live order streams (KAN-107) are `text/event-stream` responses that stay open up to 15 minutes
   and send a heartbeat every 20 seconds, so the proxy's idle read timeout must be longer than
   that (nginx's default is 60 seconds). The API sends `X-Accel-Buffering: no`, which stops nginx
   from holding events back; Caddy and Traefik pass them on as they come.
4. Start it: `docker compose -f compose.yaml up -d`.

## Deploying a new version

The deploy pipeline (`.github/workflows/deploy.yml`, KAN-197) does this when a commit on main passes
CI and is still main's newest commit. An older commit whose CI finishes late, or is run again, is
skipped, so an environment never moves back to older code. When several commits wait for the same
environment, only the newest deploys, since it holds every earlier change.

1. **Publish:** on a GitHub-hosted runner, builds the image the same reproducible way as CI's image
   job, runs the same Trivy gate (high or critical vulnerabilities with a fix stop the deploy),
   pushes it to `ghcr.io/junkerilabs/dishpatch:sha-<commit>` and checks the registry holds exactly
   the scanned manifest. From here on the image is named only by its digest.
2. **Staging:** on the staging host's own runner (see "Deploy runner"), copies the commit's
   `deploy/` and `docker/mosquitto/` files into the deploy directory and runs `deploy/deploy.sh`
   with the digest. The host's `.env`, certificates and `deploys.log` are not in the repository and
   are left as they are.
3. **Staging check:** on the same runner, once the repository variable `STAGING_CHECK` is `true`,
   drives the deployed API from a new restaurant to a printed kitchen ticket
   ([staging check](staging-check.md), KAN-201). Production waits for it when it runs.
4. **Production:** the same digest, only after the owner approves the `production` environment on
   the run, and only once the repository variable `PRODUCTION_DEPLOYS` is `true` and a production
   host has a runner labelled `dishpatch-production`.

`deploy/deploy.sh` writes the digest into `APP_IMAGE` and restarts the app container. Compose waits
for its health check (`/readyz`), so Flyway's migrations have run before it takes traffic. It then
checks `/livez` and `/readyz` answer 200 on the loopback port. If either step fails it puts the
previous digest and the previous deploy files back (the pipeline keeps them in
`.previous-deploy-files` in the deploy directory), starts that again and the run fails. Every deploy, rollback and failure is a
line in `deploys.log` beside the script: time, outcome, image, commit and who started it. GitHub
keeps each environment's deployments, with who approved production. CI tests the rollback on
every build with stub `docker` and `curl` commands (`scripts/deploy-test.sh`).

Going back to the previous digest is safe because migrations are expand-then-contract (ADR 0009):
the older version still works on the migrated schema. To deploy a digest by hand, for example an
older one, run on the host: `sh deploy.sh ghcr.io/junkerilabs/dishpatch@sha256:<digest>`.

Before launch, the whole path from an empty staging host, through this deploy, to a restore from
backup is rehearsed with the [launch rehearsal](launch-rehearsal.md) (KAN-170).

## Deploy runner

GitHub-hosted runners can't reach a host behind a home router, so each deploy host runs its own
GitHub Actions runner, which only makes outbound HTTPS connections to GitHub: no inbound port,
SSH key or deploy secret is needed. The job pulls the image with the run's own short-lived token.

Staging runs on the owner's Linux server (moved there from the Mac Studio on Dec 23, owner's
decision), with Docker Engine, its runner as the `dishpatch` user, the deploy directory at
`/opt/dishpatch` and its API on a custom domain behind the server's TLS reverse proxy. The owner set
its app to 2 CPUs and up to 4 GB (`APP_CPUS=2`, `APP_MEMORY_LIMIT=4g`,
`APP_MEMORY_RESERVATION=512m`, Dec 23), as the server is shared and the first start runs every
migration. Production, once it has a host, is set up the same way.

Setting up the staging host, once:

1. Install Docker Engine with the Compose plugin (v2.24 or later), plus `git` and `curl`. The
   image is built for `linux/amd64`. On a Mac, OrbStack also works: it runs the image through
   Rosetta, which is slower to start but needs no setting.
2. Pick the account the runner runs as: create a user for it, for example `dishpatch`, and add
   it to the `docker` group. On a Mac, OrbStack runs per user, so the runner runs as that user's
   login. Docker access is root access on that machine, so use a machine or account that
   holds nothing else important.
3. Make the deploy directory, owned by that account, `/opt/dishpatch/` by default. The pipeline writes `deploy/`,
   `docker/mosquitto/` and `.previous-deploy-files/` inside it. Copy `deploy/.env.example` to
   `deploy/.env` there, fill it in and `chmod 600` it. On staging set
   `COMPOSE_PROFILES=local-db,printing,mailpit,stripe-forward` and send mail to Mailpit (see `.env.example`), so test
   orders never email anyone real, and give test restaurants no SMTP account of their own.
4. The repository belongs to the `junkerilabs` organization, so the runner is registered in a
   runner group that only the deploy workflow can use. In the organization's Settings, Actions, Runner groups,
   New runner group:
   - **Name:** `dishpatch-deploy`.
   - **Repository access:** Selected repositories, `dishpatch` only, and tick "Allow public
     repositories" (the group refuses public repositories otherwise).
   - **Workflow access:** Selected workflows, `junkerilabs/dishpatch/.github/workflows/deploy.yml@refs/heads/main`.
     A workflow in a pull request, or `deploy.yml` from any other branch, then can't get this
     runner, so pull request code never runs on the machine that holds staging's `.env`.

   GitHub's documentation doesn't say clearly which plans have the workflow access setting. If the
   group shows no "Selected workflows" choice, keep step 6 below as the only guard and tell the
   project owner before staging holds anything that matters.
5. In the runner group, New runner, pick the host's system (Linux x64, or macOS ARM64 for a Mac)
   and follow GitHub's commands as that account. When asked for
   labels, add `dishpatch-staging` (`dishpatch-production` on the production host); the deploy
   jobs ask for that label and no operating system. Install it as a service:
   `sudo ./svc.sh install dishpatch` and `sudo ./svc.sh start` on Linux, or `./svc.sh install` and
   `./svc.sh start` on a Mac.
6. In the repository's Settings, Actions, General, set "Require approval for all external
   contributors" for workflows from forks. Approve a fork's workflows only after reading the pull
   request, and never one that changes `.github/` or names `self-hosted`.
7. In the repository's Settings, Environments, create `staging` and `production`. On
   `production`, add yourself as a required reviewer and allow only the `main` branch.
8. If the deploy directory isn't `/opt/dishpatch`, set `DEPLOY_DIR` as a variable of that
   host's environment, not of the repository, so the other environment keeps its own. Staging
   uses the default and sets none.

No repository secrets are needed for deploys. The application's own secrets stay in the host's
`.env`.

## Staging extras

Staging needs three things production doesn't, so the staging check (KAN-201) can sign up a
customer, take a test payment and print a kitchen ticket. Run the commands in the deploy directory.

1. **Stripe events.** Staging sits behind a home router that Stripe can't reach, so the
   `stripe-forward` service (the Stripe CLI) keeps a connection open to Stripe and forwards the test
   events the app handles: connected accounts' events to `/webhooks/stripe/connect`, the platform's
   own to `/webhooks/stripe/platform`. It uses `STRIPE_SECRET_KEY`, which must be a test key.
   1. Add `stripe-forward` to `COMPOSE_PROFILES` in `deploy/.env`.
   2. Print the CLI's signing secret:
      `docker compose -f compose.yaml run --rm stripe-forward listen --print-secret`.
   3. Put that `whsec_...` value in both `STRIPE_WEBHOOK_SECRET` and
      `STRIPE_CONNECT_WEBHOOK_SECRET`, since the CLI signs everything it forwards with one secret.
   4. `docker compose -f compose.yaml up -d` starts the forwarder and restarts the app with the
      secrets.

   The secret stays the same across restarts. Staging needs no webhook endpoints in the Stripe
   Dashboard. If the forwarder is down, events are not replayed; the abandoned-order job still
   settles paid orders with Stripe.
2. **Turnstile.** Use Cloudflare's public test keys, which always pass and accept only the test
   widget's dummy token: `TURNSTILE_SITE_KEY=1x00000000000000000000AA` and
   `TURNSTILE_SECRET_KEY=1x0000000000000000000000000000000AA`. They are not secrets. Production
   keeps its real keys.
3. **Test printer account.** The staging check connects a fake printer to the broker over TLS as
   its own account:
   1. Pick an id for it, such as `STAGINGCHECK01` (letters, digits, `-` or `_`).
   2. Make its password: `openssl rand -base64 24`.
   3. Add `id:password` to `MQTT_PRINTER_ACCOUNTS` in `deploy/.env`, space-separated from the other
      printers, and restart the broker: `docker compose -f compose.yaml up -d mosquitto`.
   4. Save the id as the `staging` environment's `STAGING_PRINTER_CPU_ID` secret on GitHub, and the
      password as `STAGING_PRINTER_PASSWORD`.

To try the web apps against staging, with test sign-ins for every role, see
staging-ui-testing.md.

## Proxy trust and CORS

The application reads the client's address and the original scheme from `X-Forwarded-For` and
`X-Forwarded-Proto`, but only when the request comes from an address listed in `TRUSTED_PROXIES`.
That keeps rate limits, audit logs and HSTS working behind the proxy without letting a client
fake those headers.

- Compose gives the deployment its own network, `DEPLOY_SUBNET` (default `172.31.250.0/24`).
  The reverse proxy reaches the app through the published loopback port, so inside the container
  its connections arrive from that network's gateway, the subnet's first address
  (`172.31.250.1`). `TRUSTED_PROXIES` lists only that address.
- Pick another `DEPLOY_SUBNET` if that range is already used on the host, and change
  `TRUSTED_PROXIES` to match.
- The database container sits on a second, internal network of its own, which only the app joins
  (KAN-284). The broker, Mailpit and the Stripe forwarder can't reach it, and it has no route out.
  The default network keeps the app's route out and the gateway above, so `TRUSTED_PROXIES` stays
  the same. The first deploy with this change recreates the database container on the new network,
  so the database restarts once; its data volume is kept.
- On the first deploy to a host, confirm the trust once with
  `curl -sI https://<api-domain>/api/v1/` (any path works, even one that answers 403). The app
  sends `Strict-Transport-Security` only when it believes the proxy's `X-Forwarded-Proto: https`,
  so the header in the response shows the proxy is trusted. If it is missing, either the proxy doesn't send `X-Forwarded-Proto` or its
  connections come from another address; find that address with
  `docker network inspect <project>_default` and put it in `TRUSTED_PROXIES`.
- `CORS_ALLOWED_ORIGINS` lists the frontend's exact origins, comma-separated, for example
  `https://app.example.com`. A wildcard, path or trailing slash stops the application at startup.
- `ACCESS_TOKEN_ISSUER` is the API's public URL. `ACCESS_TOKEN_CUSTOMER_KEYS`,
  `ACCESS_TOKEN_STAFF_KEYS` and `ACCESS_TOKEN_OPERATOR_KEYS` are each audience's signing secrets,
  newest first, comma separated, at least 32 characters, never shared between audiences or
  environments (`openssl rand -base64 48`). A missing, short or shared secret stops the
  application at startup. To rotate, put the new secret first, deploy, and remove the old one
  once `ACCESS_TOKEN_TTL` (15 minutes by default) has passed.
- `ACCESS_TOKEN_CUSTOMER_PRIVATE_KEYS`, `ACCESS_TOKEN_STAFF_PRIVATE_KEYS` and
  `ACCESS_TOKEN_OPERATOR_PRIVATE_KEYS` are optional (KAN-183). Set one and that audience's tokens
  are signed with it (RS256) instead of the secret, and its public key is published at
  `/.well-known/jwks/customer`, `/.well-known/jwks/staff` or `/.well-known/jwks/operator`, so
  another service can verify tokens without holding a secret. Each is an RSA key of at least 2048
  bits, never shared between audiences or environments:
  `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -outform DER | openssl base64 -A`.
  - To switch, add the private key, keep the secret, and deploy. Nobody is signed out: tokens
    signed with the secret work until they expire, and refresh cookies don't depend on either key.
    Once `ACCESS_TOKEN_TTL` has passed, empty the audience's secret (`ACCESS_TOKEN_CUSTOMER_KEYS=`).
    Before a rollback to a release without KAN-183, put the secret back.
  - To rotate, list the new key second and deploy, so it is published first. Ten minutes later,
    twice as long as readers may keep the key set, move it to the front and deploy. Remove the old
    one after `ACCESS_TOKEN_TTL`. With no other service reading the keys, put the new one first
    straight away.
- `MAIL_HOST`, `MAIL_SMTP_PORT`, `MAIL_USERNAME` and `MAIL_PASSWORD` are the platform's SMTP
  account, used for mail to owners, staff and operators, and to the guests of restaurants
  without their own account. STARTTLS on
  port 587 is required by default; for TLS from the first byte set `MAIL_SMTP_PORT=465`,
  `MAIL_IMPLICIT_TLS=true` and `MAIL_STARTTLS=false`. `MAIL_FROM_ADDRESS` and `MAIL_FROM_NAME`
  are the sender. A missing host or sender address stops the application at startup. Without
  `MAIL_FROM_NAME` the sender is the platform's public name, `dishpatch.branding.name` in
  `application.yml`. An `.env` made before KAN-337 still sets the old name; remove that line.
- `SECRETS_KEYSET` is a Tink key set in JSON that encrypts secrets stored in the database, such as
  restaurants' SMTP passwords. Use a different key set per environment and keep it in the secret
  store; a missing or unreadable key set stops the application at startup. How to make and rotate
  it is in [secret encryption](secret-encryption.md).
- `TURNSTILE_SECRET_KEY` and `TURNSTILE_SITE_KEY` are the site's Cloudflare Turnstile keys; the
  prod profile has no default for either, so a missing one stops the application at startup. The
  widget's token counts only on the hosts in `CORS_ALLOWED_ORIGINS` and the restaurant's own
  domains, so add the same hosts to the widget in the Cloudflare dashboard.
- `TURNSTILE_GUEST_CHECKOUT` asks for the bot check when a guest places an order (KAN-329). It is off
  by default, because it refuses every guest order from a storefront that sends no token. Turn it on
  once the storefront sends one with the action `guest-order`.
- `TURNSTILE_EVERY_SIGN_IN` asks for the bot check at every customer and staff sign-in, not only after
  refused ones (KAN-411). It is off by default, because it refuses every sign-in from a page that
  sends no token. Turn it on once the storefront and the restaurant admin both send one with the
  action `sign-in`, a new one for each try, the authenticator code included. Passkeys and people
  already signed in are not asked.
- `TURNSTILE_OPERATOR_SIGN_IN` asks for the bot check at a platform operator's password step
  (KAN-411), off by default and separate from the setting above. Turn it on once the operator console
  sends a token with the action `operator-sign-in` and its address is in `CORS_ALLOWED_ORIGINS`. If
  operators can't sign in with it on, set it back to `false` in `.env` and restart the app.
- `TURNSTILE_REQUIRE_ACTION` refuses a token whose widget named no form, so one made on one form can't
  be used on another. It is off by default, because forms that don't name themselves yet would be
  refused. Turn it on once every widget sends its action; the API's description lists them.
- `STRIPE_SECRET_KEY`, `STRIPE_PUBLISHABLE_KEY`, `STRIPE_WEBHOOK_SECRET` and
  `STRIPE_CONNECT_WEBHOOK_SECRET` are the platform's Stripe account; the application refuses to
  start without them or with a live key beside a test key. `STRIPE_ONBOARDING_RETURN_URL`,
  `STRIPE_ONBOARDING_REFRESH_URL` and `STRIPE_OAUTH_REDIRECT_URL` are the admin app's pages Stripe
  sends owners back to. Where each value comes from is in [Stripe Connect setup](stripe-connect.md).
- `APP_MEMORY_LIMIT` and `APP_MEMORY_RESERVATION` are the app container's memory limit and the
  memory the host keeps for it: `512m` and `512m` on staging, `2g` and `512m` on production. The
  JVM sizes its heap from the limit ([container image](container-image.md)).
- `PASSWORD_RESET_URL`, `INVITATION_URL`, `EMAIL_CHANGE_URL`, `GUEST_ORDER_URL` and
  `EMAIL_VERIFICATION_URL` are the web app's pages that password-reset, staff-invitation,
  email-change, guest order and email verification emails link to.
  Their defaults point at a developer's machine, so each deployment sets its own.
  Each restaurant serves the web app on its own domain, so for a restaurant with a verified
  storefront domain an email's link keeps only the page's path (and any query) and opens it on
  that domain over https: the first of its domains to be verified (KAN-297). The full URL is the
  fallback, used while a restaurant has no verified domain yet. Every restaurant's web app needs
  these pages at the same paths.
- `OPERATOR_INVITATION_URL` is the operator console's page where a new operator chooses a password
  (KAN-321), such as `https://console.example.com/accept-invite`. Leave it empty until the console
  is deployed: adding an operator then answers 503 `OPERATOR_INVITATIONS_NOT_CONFIGURED`, and the
  [setup command](../../README.md#first-platform-operator) still works.
- `CSRF_OLD_COOKIE_NAME` keeps the CSRF token in a second cookie under its old name, `XSRF-TOKEN`,
  beside `__Host-XSRF-TOKEN` (KAN-327). It is on by default. Set it to `false` once the storefront and
  the console both read the new name: from then on another subdomain can no longer plant a token.
- `PASSKEY_ORIGINS` lists the exact websites people can sign in to with a passkey (KAN-190), such as
  `https://shop.example.com,https://console.example.com`. Empty, the default, switches passkeys off:
  adding one or signing in with one answers 503 `PASSKEYS_NOT_AVAILABLE`, and everything else works
  as before. Add a website once its pages offer passkeys; it must be in `CORS_ALLOWED_ORIGINS` too,
  unless it shares the API's address. A passkey belongs to the website it was
  made on, so people have to add new ones after its address changes; until then they sign in with
  their password, which they can reset by email.
- `PASSKEY_APP_ORIGINS` lists the Android apps that may sign in with those websites' passkeys
  (KAN-364), each as `android:apk-key-hash:` and the SHA-256 of its signing certificate in URL-safe
  Base64 without padding. Leave it empty until there is an Android app. An iPhone app needs no entry
  here: the website names the app in its `apple-app-site-association` file.
- `PUSH_PROVIDER` (`none`, or `expo`) and `EXPO_ACCESS_TOKEN` send messages to the phones that have an
  app ([messages to phones](push-messages.md), KAN-371).
- `PROGRAM_APPROVAL_PAGE` is the web page where an owner approves a program from outside, such as
  `https://app.example.com/connect` (KAN-372, [program access](../security/program-access.md)). Empty,
  the default, keeps every address for such programs closed. `ACCESS_TOKEN_ISSUER` has to be the
  address programs reach the API at, since they compare the two.
- `PLATFORM_ALLOWED_NETWORKS` limits the platform operator routes to the listed networks. Production
  needs it; staging may leave it empty, which allows any address and logs a warning at startup.
- `GOOGLE_MAPS_SERVER_KEY` and `GOOGLE_MAPS_BROWSER_KEY` are optional; without the server
  key address lookups answer 503, and so do delivery orders, which are priced from their address
  (KAN-328), so set it before a restaurant delivers. `GOOGLE_MAPS_DAILY_CLIENT_BUDGET` (100) is how many new addresses one visitor may
  look up a day. Set a daily quota on the server key in Google Cloud as well, which holds
  whatever the application does.
- `MEDIA_BUCKET_ENDPOINT`, `MEDIA_BUCKET_REGION`, `MEDIA_BUCKET_NAME`, `MEDIA_BUCKET_ACCESS_KEY_ID`,
  `MEDIA_BUCKET_SECRET_ACCESS_KEY` and `MEDIA_PUBLIC_URL` are the bucket pictures live in, at any
  S3-compatible provider. They are optional together: with none, picture uploads answer 503; with
  only some, the application stops at startup. What to set up at the provider, and
  `MEDIA_BUCKET_PATH_STYLE`, are in [picture storage](picture-storage.md).
- `PRINTING_ENABLED` turns printing on. `MQTT_HOST`, `MQTT_PORT` (8883 by default) and
  `MQTT_TLS` (on by default) point at the printers' broker, and `MQTT_WORKER_USERNAME` and
  `MQTT_WORKER_PASSWORD` are the application's account there. With printing on, a missing host or
  account stops the application at startup. Each printer signs in with its own account named after
  its printer id; it reads only its command topic `Prn<printer id>` and writes the shared
  `PrintSuccess` reply topic and `heartbeat` topic (the local rules are in
  `docker/mosquitto/acl`). `PRINT_ACK_TIMEOUT` (15s) and `PRINT_MAX_ATTEMPTS` (3) tune how long
  the application waits for each printer acknowledgement and how often it sends a job no printer
  confirmed receiving. A printer shows as offline once it has sent nothing for
  `PRINTER_OFFLINE_AFTER` (90s; printers send a heartbeat every 30 seconds).
- A location can print through a broker its restaurant runs (KAN-210); its owner sets that in the
  app, and the runbook has [the steps](runbooks.md#a-location-with-its-own-printer-broker). Such a
  broker must use TLS with a certificate from a public authority and have a public address.
  `PRINTING_ALLOW_UNSAFE_OWN_BROKERS=true` lifts both rules for local development only; production
  refuses it.

### What production refuses

With `DEPLOY_ENVIRONMENT=production` the application stops at startup and names every setting that
is wrong (KAN-275):

- `TURNSTILE_ENABLED=false`, or one of Cloudflare's public test keys.
- An address without `https://`: `ACCESS_TOKEN_ISSUER`, `CORS_ALLOWED_ORIGINS`, the web app and
  console pages that emails link to, the three Stripe pages, `MEDIA_BUCKET_ENDPOINT` and
  `MEDIA_PUBLIC_URL`. The optional ones may stay empty.
- `OTLP_METRICS_ENABLED=true` with an `OTLP_METRICS_URL` that isn't `https://`, or a trace exporter
  address (`MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT`) that isn't.
- A `DATABASE_URL` without `sslmode=verify-full`.
- An empty `PLATFORM_ALLOWED_NETWORKS`. List the operators' networks, or say that any address may
  reach the operator routes with `0.0.0.0/0,::/0`.

Only `staging` and `load-test` are let through, because they run on test keys and a database
container. Any other name counts as production. On those two an empty `PLATFORM_ALLOWED_NETWORKS`
is only a warning in the log.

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

## Managed database

Production's database is a DigitalOcean managed PostgreSQL cluster in the same region and VPC
network as the Droplet, so the app reaches it over the private network. The cluster runs the
backups, minor upgrades and failover, which a database container on the Droplet would leave to
us. Checked against DigitalOcean's documentation on Dec 21, 2026:

- PostgreSQL 18 is offered, and PostGIS and `pg_stat_statements` are on its list of supported
  extensions.
- The smallest cluster (1 GiB of memory, 1 vCPU) allows 22 connections. The app's pool
  (`DATABASE_POOL_MAX_SIZE`, 10) plus the migration connection fits; keep the pool at 15 or below.
- Full backups run daily, with point-in-time recovery within the previous seven days.
- Connections use TLS. The app checks the cluster's certificate against its CA
  (`sslmode=verify-full`), so a connection to anything else fails.

To set it up, once the owner has created the cluster and the Droplet:

1. In the cluster's settings, add the Droplet as its only trusted source, and create a database
   named `dishpatch`.
2. Download the cluster's CA certificate from its connection details, save it on the Droplet as
   `ca-certificate.crt` in `DATABASE_CA_DIR` (for example `/etc/dishpatch/database-ca`), and
   make it readable by the app's user.
3. In `deploy/.env`, leave `local-db` out of `COMPOSE_PROFILES`, set `POSTGRES_USER` and
   `POSTGRES_PASSWORD` to the cluster's admin login (`doadmin`), `POSTGRES_DB=dishpatch`, and
   `DATABASE_HOST`, `DATABASE_PORT`, `DATABASE_URL` and `DATABASE_CA_DIR` to the cluster's
   private host and port, as `deploy/.env.example` shows.
4. Create the application's own login (see "Database logins"):
   `docker compose -f compose.yaml run --rm database-setup`.
5. Start the app: `docker compose -f compose.yaml up -d`. The first migration creates PostGIS.

If the app can't connect because of the certificate's host name, stop and tell the owner; don't
lower `sslmode` to get around it.

## Database logins

Each environment has two database logins (KAN-209):

- **Schema owner** (`POSTGRES_USER`): runs the Flyway migrations on startup, passed to the app as
  `DATABASE_MIGRATION_USERNAME` and `DATABASE_MIGRATION_PASSWORD`.
- **Application login** (`DATABASE_USERNAME`): what the app's connection pool uses. Migration V24
  lets it read and write rows and nothing more. It cannot create, alter or drop anything, can only
  add and read audit events, and cannot change Flyway's history. The audit triggers stay as a
  second guard.

The database container creates the application login from `DATABASE_USERNAME` and
`DATABASE_PASSWORD` when its volume is first created (`deploy/postgres/create-runtime-login.sh`).
On the managed cluster, `docker compose -f compose.yaml run --rm database-setup` runs the same
script against the cluster; run it again to change that login's password.
For a database that already exists, or to change that login's password, run the script once by
hand: `docker compose -f compose.yaml exec postgres sh
/docker-entrypoint-initdb.d/10-create-runtime-login.sh`, then restart the app. The app refuses to
migrate when the login is missing or when both logins are the same.

## Database extensions

PostGIS ships in the image, and the server preloads `pg_stat_statements`. Both extensions are
created by the first Flyway migration (KAN-35), so every environment, including Testcontainers,
gets them the same way.

## Configuration checks

The container image runs the `prod` profile. Under it the application refuses to start, before it
opens a database connection or runs a migration, when `DATABASE_URL`, `DATABASE_USERNAME`,
`DATABASE_PASSWORD`, `DATABASE_MIGRATION_USERNAME` or `DATABASE_MIGRATION_PASSWORD` is missing or
blank, or a password is shorter than 16 characters. Generate
one with `openssl rand -base64 32`. Spring Boot's startup report lists every rejected setting at
once; the log masks the values of secret settings. The API documentation is switched off under
`prod`. Settings added by later stories are validated the same way.

## Secrets

- Secrets live only in `deploy/.env` on the host, readable by its owner. Git ignores it, and it
  is never copied into the repository, tickets or chat.
- Staging uses sandbox Stripe and DoorDash credentials and its own MQTT account and topics. Each
  integration story adds its settings to `deploy/.env.example` when the integration is built.

## Printer broker

The in-store cloud printers and the worker role meet on an Eclipse Mosquitto 2 broker (KAN-205),
pinned by tag and digest to the same image as local development and the tests
(`eclipse-mosquitto:2.0.23`). It runs as the image's `mosquitto` user (uid 1883) with a read-only
file system, no Linux capabilities and no privilege gain; only its data volume is kept, and the
password file and access rules start.sh writes live in memory (KAN-284). Its configuration is
kept as code in `deploy/mosquitto/`:

- **TLS only, on 8883.** The certificate and key are mounted from the host at
  `/mosquitto/certs/fullchain.pem` and `/mosquitto/certs/privkey.pem`, readable only by the
  broker. They never enter the repository. The broker reads them at start, so restart it after
  each renewal. The worker role always uses TLS. A plain listener for printers that can't use
  TLS exists but is off (see "Plain port for printers without TLS" below).
- **Accounts.** No anonymous access. The worker account comes from `MQTT_WORKER_USERNAME` and
  `MQTT_WORKER_PASSWORD`, and one account per printer from `MQTT_PRINTER_ACCOUNTS`, all in
  `deploy/.env`. `docker/mosquitto/start.sh` builds the password file from them at every start.
  Printers the app gives a login to (KAN-293) sign in through Mosquitto's Dynamic Security plugin
  instead: the app adds, replaces and removes those accounts over the plugin's control topic with
  the worker's login while the broker runs, and the plugin keeps them in
  `dynamic-security.json` in the data volume. The plugin only signs printers in; the topic rules
  below still decide what each may read and write.
- **Topic rules (`deploy/mosquitto/acl`).** Each printer reads only its own command topic and
  writes the shared reply and heartbeat topics. The worker writes command topics, reads only
  replies and heartbeats, and uses the plugin's `$CONTROL/dynamic-security/` topics. `DeployBrokerIT` checks these rules and the TLS listener against this
  exact configuration.
- **Persistence on**, so QoS 2 jobs survive a restart. No WebSocket listener.

The broker runs on the staging Docker host, as the `mosquitto` service in `deploy/compose.yaml`
(owner's decision, Dec 19). It starts only on hosts whose `deploy/.env` sets
`COMPOSE_PROFILES` with `printing` in it; production leaves it out until go-live, and each
environment has its own accounts, certificate and data volume. To set it up on a host:

1. Copy `docker/mosquitto/start.sh` beside the deploy directory, keeping the repository layout
   (`/opt/dishpatch/docker/mosquitto/start.sh` next to `/opt/dishpatch/deploy/`), along with
   `deploy/mosquitto/`.
2. Point a DNS name at the host for the broker, get a certificate for it, and put
   `fullchain.pem` and `privkey.pem` in `MQTT_CERT_DIR`, readable by uid 1883 only. Restart the
   broker after each renewal: `docker compose -f compose.yaml restart mosquitto`.

   Staging uses a self-signed certificate for now (owner's decision, Dec 23), so the broker
   starts and the stack runs. Real printers and the app don't trust it: the app's broker
   connection keeps failing and retrying, which it logs, and printing on staging waits for a
   real certificate. The app's health check doesn't depend
   on the broker, so deploys still pass. To make one, valid for a year:
   `openssl req -x509 -newkey rsa:2048 -nodes -days 365 -subj "/CN=$MQTT_HOST" -addext "subjectAltName=DNS:$MQTT_HOST" -keyout privkey.pem -out fullchain.pem`.
3. In `deploy/.env`, add `printing` to `COMPOSE_PROFILES` (`COMPOSE_PROFILES=local-db,printing`
   on staging), and set `MQTT_HOST` to that name, the worker account, one
   `MQTT_PRINTER_ACCOUNTS` pair per printer, and `PRINTING_ENABLED=true`.
4. Open TCP port 8883 (`MQTT_PUBLIC_PORT`) in the host's firewall, then
   `docker compose -f compose.yaml up -d`.

The app reaches the broker by `MQTT_HOST` inside the host (a network alias), so its TLS
connection checks the same certificate the printers see. Monitoring and alerts (KAN-169) and the
runbook for restarts, adding a printer and rotating credentials (KAN-203) come with those
stories.

### Private CA for the staging broker

Staging's broker can use a certificate from a private CA, for example one made for the test
printers on the home network. The app then has to trust that CA, or its MQTT connection fails the
TLS check. The app uses the JVM's own truststore, and a custom one replaces the default, so the
truststore must keep the JDK's CAs and add the private one:

1. `scripts/make-truststore.sh ca.pem /opt/dishpatch/truststore` (needs only Docker) writes
   `truststore.p12` there, with the JDK's CAs and `ca.pem`. Run it again when the CA changes.
2. In `deploy/.env`, set `APP_TRUST_DIR=/opt/dishpatch/truststore` and
   `APP_JDK_JAVA_OPTIONS="-Djavax.net.ssl.trustStore=/etc/dishpatch/truststore/truststore.p12 -Djavax.net.ssl.trustStorePassword=changeit -Djavax.net.ssl.trustStoreType=PKCS12"`.
   The password is the JDK's own, for a file of public certificates only. These options are read
   next to the image's `JAVA_TOOL_OPTIONS`, so its memory settings still apply.
3. `docker compose -f compose.yaml up -d app`, then set `PRINTING_ENABLED=true`.

Production uses a certificate from a public CA and leaves both settings out.

### Plain port for printers without TLS

The HSPOS HS-C830ULWB checked on Dec 21, 2026 (KAN-142) has no documented TLS support. If it
can't connect on 8883, the broker can also listen for printers on plain MQTT, port 1883:

- **Off by default.** It runs only when the broker is started with
  `deploy/compose.plain-printers.yaml`, which sets `MQTT_PLAIN_PRINTER_LISTENER=true`, publishes
  port 1883 (`MQTT_PLAIN_PRINTER_PORT`) and mounts `deploy/mosquitto/printer-plain.conf`.
- **Printers only, with their own passwords.** The plain listener has its own password file, built
  from `MQTT_PLAIN_PRINTER_ACCOUNTS` alone (KAN-270), so the worker can't sign in there and keeps
  using TLS. A password read off the plain port doesn't open the TLS port either: a printer on
  the plain port gets a password no other account uses, and the broker refuses to start if a plain
  password repeats a TLS, worker or other plain password, or a plain account takes the worker's
  name. The topic rules are the same as on 8883, so a
  printer still reads only its own command topic.
- **The risk.** On this port the printer's password and every kitchen ticket, including customer
  names, phone numbers and delivery addresses, cross the internet unencrypted. Someone who can
  watch that traffic could read the tickets and use the printer's login, on the plain port only,
  to read its jobs or send false replies and heartbeats for it. Other printers, the TLS port and
  the worker stay out of reach.
- **Before turning it on**, the owner signs off this risk, recorded in KAN-205. A firewall
  outside the host then admits port 1883 only from the restaurants' public addresses: on
  DigitalOcean, a Cloud Firewall inbound rule for TCP 1883 listing those addresses (it costs
  nothing). A firewall on the host itself, such as ufw, is not enough, because Docker publishes
  ports around it. A restaurant whose address changes needs the rule updated, or its printers
  can't connect.

To turn it on: `docker compose -f compose.yaml -f compose.plain-printers.yaml up -d`, then point
each printer at port 1883. While it is on, every command that starts or restarts the broker
needs both files, or the broker comes back without port 1883. To turn it off, start the broker
again without the second file.
`DeployBrokerIT` checks that the port stays closed by default, admits only printers when turned
on, and applies the same topic rules.

### Testing with real printers

Until the staging host runs the broker, real printers are tested against the local development
broker, opened to the local network for the length of the test.
[Testing with real printers](printer-test.md) has the steps and the script that adds each printer
and prints a test page on it.

## Backups

Staging's database volume is ours to back up, since staging doesn't run on a managed database.
Production's managed cluster takes daily backups with seven days of point-in-time recovery.
KAN-202 sets up and tests the backup and restore for both, and KAN-203 turns it into a runbook.

## Still to add

- Production's custom domain on its reverse proxy, once its host is chosen. Staging's is in place.

## Monthly cost

The hosting budget is under $50 a month for everything until there are paying customers.

| Item | Monthly cost |
|---|---|
| Staging: the owner's Linux server, with its own deploy runner | No added cost |
| Production: DigitalOcean Basic Droplet, 4 GiB, 2 vCPU, 80 GiB disk | $24.00 (from launch) |
| Production: DigitalOcean managed PostgreSQL, 1 GiB, 1 vCPU | $15.15 (from launch) |
| GitHub Actions and the GitHub container registry | Free for this public repository |
| Grafana Cloud free tier | Free |
| MQTT broker (KAN-205) | Runs on the staging Docker host, no added cost |

Prices are DigitalOcean's list prices checked on Dec 21, 2026; the sizes are confirmed by the load
test (KAN-194) before anything is bought. Update this table whenever a host, a plan or a price
changes.
