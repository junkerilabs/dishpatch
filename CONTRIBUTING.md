# Contributing

This guide sets the conventions every change follows. It builds on
[Google Java Style](https://google.github.io/styleguide/javaguide.html), enforced by Spotless
(google-java-format) and Checkstyle (`config/checkstyle/google_checks.xml`), and on common Spring
Boot practice. `./mvnw verify` must pass before a pull request is opened.

When a rule here and the code disagree, fix the code or change the rule in the same pull request.
A rule that cannot be checked by a tool is checked in review.

## Engineering Rules — Simplicity First

Choose the simplest reliable solution in this order:

1. Skip unnecessary features (YAGNI).
2. Reuse existing code and project conventions.
3. Prefer Java standard libraries and Spring Boot capabilities.
4. Prefer mature, battle-tested Maven dependencies over custom implementations.
5. Write custom code only when existing solutions cannot adequately meet requirements.

**Implementation rules:**

- Follow established architecture and Java/Spring Boot coding standards.
- Prefer actively maintained, secure, well-documented libraries with proven production adoption.
- Manage dependency versions centrally through Maven BOMs where available.
- Avoid redundant dependencies, premature abstractions, boilerplate, and speculative code.
- Build reusable functionality once; never duplicate business logic.
- Fix root causes and inspect all affected callers.
- Keep changes small, readable, and complete.
- Preserve validation, error handling, and security safeguards.
- Test all non-trivial logic and reuse existing test infrastructure.
- Comment only non-obvious decisions.
- Document known shortcuts and when to replace them.

**Never compromise:** security, correctness, data integrity, accessibility, or explicit requirements.

**Core principle:** Reuse before building. Prefer proven solutions over custom code. Minimize complexity without sacrificing engineering quality.

### Choosing a library and its version

- Before a library or version goes into a Jira card, `pom.xml` or a pull request, check its
  current stable release on Maven Central or the project's release page. Use the version the
  Spring Boot BOM manages when there is one; otherwise use the latest stable release that supports
  Spring Boot 4.2 and Java 21.
- Say in the pull request which version was checked and where.
- Skip libraries with no release in about two years unless nothing maintained exists, and say so.
- Custom code that a library could replace needs a sentence in the pull request on why the library
  does not fit.

## Toolchain

- Java 21 (Temurin), Maven via `./mvnw`, Spring Boot 4.2 ([ADR 0003](docs/decisions/0003-spring-boot-4.md)).
- `./mvnw spotless:apply` formats the code. Do not hand-format.
- `./mvnw verify` runs formatting check, Checkstyle, Error Prone, unit and integration tests,
  architecture tests, and coverage.
- Main sources compile with `-Werror`: fix a compiler or Error Prone warning, do not suppress it.
  If a check is wrong for this codebase, disable it in `pom.xml` with a comment giving the reason.
- Error Prone needs access to internal javac packages; `.mvn/jvm.config` grants it, so always
  build through `./mvnw`.
- No Lombok, WebFlux, Redis or Kafka. The Maven Enforcer plugin rejects them. Pick any other
  dependency by the order in [Simplicity First](#engineering-rules--simplicity-first), and say in
  the pull request why it is needed and which version was checked.

## Package layout

Package by module (business area), then by layer inside the module. The modules, their public
API and the allowed dependencies between them are fixed in
[ADR 0002](docs/decisions/0002-modular-monolith.md) and checked by ArchUnit on every build.

```
dev.manish.dishpatch
  order/            public API of the module: interfaces, records, domain events
    api/            @RestController, request and response records
    application/    use-case services (transaction boundaries)
    domain/         entities, value objects, rules
    infrastructure/ Spring Data repositories, JdbcClient queries, external clients
  shared/           money, time, errors, tenancy, jobs, security, observability
```

- Other modules use only a module's root package, never its sub-packages.
- Controllers are thin: validate input, call one service method, map the result.
- Entities never leave the application layer. APIs use records as DTOs.

## Naming

- Classes `UpperCamelCase`, methods and fields `lowerCamelCase`, constants `UPPER_SNAKE_CASE`.
- Name classes for what they do, with a suffix for their role: `OrderPlacementService`,
  `StripeWebhookController`, `MenuItemRepository`, `CreateOrderRequest`, `OrderResponse`,
  `OrderNotFoundException`. No `Manager`, `Helper` or `Util` catch-alls.
- Booleans read as questions: `isActive`, `hasExpired`.
- A constant that holds the name of a token, password, secret or key, not its value, says what
  kind of name it is with one of these endings: `_KEY` (a session or map key), `_FIELD`,
  `_HEADER`, `_PARAM` or `_CLAIM`, for example `ACCESS_TOKEN_KEY = "accessToken"` or
  `WEBHOOK_SECRET_FIELD = "webhookSecret"`. A non-secret value is named for its own kind, such as
  `JWT_TYPE = "at+jwt"`. Never a name that is only `TOKEN`, `SECRET`, `PASSWORD` or `API_KEY` beside
  a string literal: secret scanners read that as a leaked credential.
- Abbreviations are written as words: `HttpClient`, `orderId`. `IT` appears only as the
  integration-test suffix.

## Java code

- Constructor injection only, with `final` fields. No field or setter injection.
- Make classes `final` unless they are designed for extension.
- Records for DTOs, value objects and events. Sealed interfaces for closed sets of outcomes, with
  pattern matching and switch expressions where they read better.
- Immutable by default: records, `List.copyOf`, unmodifiable collections, no setters on value types.
- `Optional` is a return type only, never a field or parameter.
- Never return `null` from a public method and never pass `null` into one. Return `Optional`, an
  empty collection, or throw.
- Validate arguments at the boundary: Bean Validation on request records, `Objects.requireNonNull`
  in record compact constructors. Use the built-in Jakarta constraints (`@NotBlank`, `@Size`,
  `@Email`, `@Pattern`, `@Digits`, `@Min`, `@Future`, ...) and `@Valid` on nested records and list
  elements. Phone numbers use `@Phone` (Google libphonenumber, E.164 form); write a new constraint
  only when no built-in one or proven library covers the rule.
- Controllers mark the body `@Valid` and put constraints straight on path and query parameters.
  A failure returns 400 `VALIDATION_FAILED` with an `errors` list of `field`, `code` (the
  constraint's name, such as `NotBlank`) and `message`, built by `GlobalExceptionHandler`.
- Configuration goes through typed `@ConfigurationProperties` records annotated `@Validated`,
  with Bean Validation on each value (`@NotBlank`, `@Positive`, `@DurationMin`, `@Size(min = 32)`
  for signing keys), so a missing or malformed setting stops the application at startup through
  Spring Boot's own failure report. `@Value` is not used. ArchUnit enforces both.
- Every environment variable the application reads is listed in `.env.example` with a comment;
  `EnvironmentExampleTest` fails the build when one is missing.
- Profiles: `local` for development, `test` for tests that need one, `prod` for staging and
  production (the container image turns it on). Under `prod`, secrets have no defaults, so a
  missing value fails binding.
- Public classes and methods outside tests carry Javadoc that says why, not what.

## Money and time

- Money is a value object wrapping `BigDecimal` with an explicit currency and scale. Never `double`
  or `float` for money, in code, JSON or the database.
- Every division or scale change states its `RoundingMode`. Never rely on a default.
- Time is `Instant` in code and `timestamptz` in the database, always UTC. Business hours use
  `LocalTime` with the location's `ZoneId`.
- Inject a `Clock` and read the time from it, so tests control time. Never call `Instant.now()` directly.

## Errors

- Business failures throw `DomainException` (Spring's `ErrorResponseException`) with one of the
  module's error codes, or a subclass of it when the failure carries extra properties. Never throw
  `RuntimeException`, `Exception` or `Throwable` directly (ArchUnit rejects it).
- Each module lists its codes in its own enum implementing `ErrorCode` (status, title, stable
  `UPPER_SNAKE_CASE` name). Platform codes are in `PlatformErrorCode`. No module edits another's.
- `GlobalExceptionHandler` extends Spring's `ResponseEntityExceptionHandler`, which already maps
  the framework's exceptions to RFC 9457 problem details (`application/problem+json`). It only
  adds `code`, `type`, `instance` and `requestId`. Controllers do not build error responses.
- Unexpected errors return a generic 500 problem with a correlation id. The detail goes to the
  logs only.
- Do not catch an exception unless you handle it. No empty catch blocks, and no catch that only
  logs and rethrows.

## Logging

- SLF4J with placeholders, never string concatenation. No `System.out` or `java.util.logging`
  (ArchUnit rejects both).
- Logs are structured JSON (Logstash layout) on the console in every environment. Put
  identifiers in key-value fields with `atInfo().addKeyValue(...)` (`orderId`, `locationId`)
  rather than in the message text. Field names shared across modules live in `LogFields`.
- Every request gets an `X-Request-Id`: a valid incoming value (1 to 64 characters of letters,
  digits, `.`, `_` or `-`) is kept, anything else is replaced with a new UUID. The id is echoed
  in the response header and carried in every log line as `requestId`. `tenantId` and `userId`
  are added by the tenancy and security filters once they exist.
- Background tasks (db-scheduler) whose data implements `RequestIdTaskData` carry the request id
  that scheduled them, and it is put back in the MDC as `requestId` while they run, so their logs
  join the request that started them. The same text carries the trace, so the run is part of the
  request's trace too.
- Log lines also carry `traceId` and `spanId` ([tracing](docs/operations/tracing.md)). An
  observation or span of our own follows the same rule on personal data as the logs, and holds no
  tenant, user or order id either.
- Never log secrets, tokens, passwords, card data or personal data (names, emails, phone numbers,
  addresses). Log an id instead. `SensitiveDataMasker` masks recognisable secrets, cards, emails
  and phone numbers in every string value as a safety net; it is not a licence to log them.
- One completion line is logged per request (`method`, matched `route`, `status`,
  `durationMs`). Do not add per-request access logging elsewhere.
- Metrics: Spring Boot already records HTTP requests, the connection pool, the JVM and
  db-scheduler tasks. A feature adds a business meter only when an alert or dashboard needs it,
  with `MeterRegistry` (`Counter`, `Timer` or a gauge), named `dishpatch.<area>.<thing>`, for
  example `dishpatch.orders.placed`. Tags have a small fixed set of values (outcome, provider,
  channel), never tenant, user, order or location ids, because each value is a new series and
  the hosted service limits them. See `docs/operations/metrics.md`.
- `ERROR` is for something an operator must act on, `WARN` for something unexpected that the system
  handled, `INFO` for business events, `DEBUG` for diagnosis.

## Transactions and persistence

- `@Transactional` sits on application services, never on controllers, domain classes or
  repositories (ArchUnit rejects it). Read-only methods use `@Transactional(readOnly = true)`;
  PostgreSQL then rejects any write inside them.
- No external HTTP calls inside a database transaction. Schedule a db-scheduler task in the same
  transaction instead, and make the call when the task runs (ADR 0013).
- JPA for aggregates that are loaded and changed as a whole. `JdbcClient` with plain SQL for
  reports, exports and bulk updates.
- Fetch plans are explicit; no N+1 queries.
- `spring.jpa.hibernate.ddl-auto` is `validate` everywhere. Hibernate never changes the schema.
- Open-session-in-view is off. Load what a response needs inside the application service.
- The connection pool is the limit on concurrent database work, because virtual threads remove
  the thread limit. A request waits up to `DATABASE_POOL_ACQUIRE_TIMEOUT_MS` for a connection and
  then fails; it never queues without bound. Do not hold a connection while waiting on anything
  else.
- Every connection carries a statement timeout and a lock timeout (`DATABASE_STATEMENT_TIMEOUT`,
  `DATABASE_LOCK_TIMEOUT`). A statement that needs longer is a design problem to fix, not a
  timeout to raise.
- Statements slower than `DATABASE_SLOW_QUERY_THRESHOLD` are logged as `WARN` with their duration
  and SQL text, never with parameter values.

## Concurrency and shutdown

- Requests, `@Async` methods and scheduled jobs run on virtual threads. Write plain blocking code;
  do not add reactive types, `CompletableFuture` chains or thread pools for request work.
- No `synchronized` methods or blocks (Checkstyle rejects them). On Java 21 a virtual thread that
  blocks inside `synchronized` pins its carrier thread. Use `ReentrantLock` or a concurrent
  collection, and keep blocking calls (database, HTTP, MQTT) outside any lock.
- Limit concurrency against a scarce resource with a `Semaphore` or the connection pool, not with
  the thread count: virtual threads are not a pool and never run out.
- Shutdown is graceful: the server stops accepting connections, in-flight requests get
  `SHUTDOWN_TIMEOUT` (30s by default) to finish, and then running tasks get it again. db-scheduler
  stops picking up tasks, gives running ones 15s, interrupts them and waits 15s more; a task cut
  off runs again later. The container's stop grace period stays above twice `SHUTDOWN_TIMEOUT`.

## Background jobs

Scheduled jobs and side-effect tasks run on db-scheduler ([ADR 0013](docs/decisions/0013-db-scheduler.md)),
configured under `db-scheduler` in `application.yml`. Due tasks are claimed with `SKIP LOCKED`, so
each runs once across all instances. Operations: [docs/operations/jobs.md](docs/operations/jobs.md).

- Define a task as a Spring bean in the owning module's `infrastructure` package, with
  db-scheduler's `Tasks.recurring(...)` or `Tasks.oneTime(...)`. Do not write scheduler, lock or
  retry code, and do not use `@Scheduled` for work that must run once across instances.
- A recurring schedule comes from configuration as a cron expression with an explicit zone:
  `Schedules.cron(properties.cron(), ZoneId.of(...))`. A job that follows a tenant's local time
  reads the zone from the tenant.
- A side effect (email, print job, refund, call to another service) is a one-time task scheduled
  with `SchedulerClient` inside the business transaction: if the transaction rolls back, nothing
  is scheduled. Give it `onFailure(SideEffectRetries.retryThenKeep())`, which retries with
  backoff for about two hours and then keeps the task as failed for a manual retry. Use the
  business id (order id, refund id) as the task instance id, so scheduling twice is a no-op.
- Every task is safe to run twice: a run cut off by a crash or shutdown is run again. Key the work
  on the task instance id or on state the task checks first.
- A task for one tenant has data that implements `TenantTaskData`, built with
  `TenantTaskData.currentTenantId()` where it is scheduled. The task then runs with that tenant
  bound to `TenantContext` and in its log lines; data with no tenant is refused. Data that
  implements `RequestIdTaskData` carries the scheduling request's id into the task's logs the same
  way.
- A job for every tenant calls `TenantJobs.forEachActiveTenant(job, work)`. It reads active
  tenants in pages, runs the work for one tenant at a time with that tenant bound, and logs and
  skips a tenant whose work fails. When each tenant's work needs its own retries, schedule one
  tenant task per tenant from there instead of doing the work inline.
- A job works in bounded batches (a `LIMIT` per query, a transaction per batch) and logs the number
  of items it processed with `addKeyValue("items", n)`. One `Job run finished` line per run, with
  task, instance, outcome and duration, is logged for every task.
- Task data is a small record of ids, stored as JSON. Never put entities or personal data in it.
  Renaming a task or a field of its data record breaks the tasks already stored, so add a new
  task name instead and let the old one drain.

## Email

Email goes through `Mailer` in the `notification` module, on Spring's `JavaMailSender` and
Thymeleaf templates. A message says who it is for: `MailMessage.toGuest(...)` comes from the
restaurant, `MailMessage.toTeam(...)` (owners, staff and operators) always from the platform account
in `MAIL_*`. An owner can save the restaurant's own SMTP account (`OwnMailAccounts`), which is tested
first; guests' mail then goes through it and from its address. Without one it goes through the
platform account with the restaurant's name as sender. A failure on the restaurant's account is not
retried on the platform account, so a bad setting shows up instead of mail quietly changing sender.

- Send mail from a side-effect task, never inside a request or a business transaction. Schedule a
  one-time task with ids only (order id, tenant via `TenantTaskData`) and
  `SideEffectRetries.retryThenKeep()`; the task loads what it needs and calls
  `Mailer.send(MailMessage.toGuest(to, subject, template, variables, replyTo))`. The one exception is
  the test email an owner sends themselves and waits for.
- A template is `src/main/resources/templates/mail/<name>.html` plus a plain-text
  `<name>.txt`. The HTML uses the `mail/layout :: email(title, content)` fragment. Variables are
  escaped by Thymeleaf; never use `th:utext` with data from users. `brandName` is always set.
- A guest's email looks like the restaurant's website and everybody else's like our own screens. A
  template gets that from `look` (`EmailLook`) and holds no color, font or corner itself: headings,
  buttons and quotes come from `mail/parts.html`, other colors from `look`, such as
  `th:style="|color:${look.quiet};|"`. Styles go on each element, because many mail programs drop
  the rest. `EmailTemplatesTest` renders every template in every theme into
  `target/email-previews`; give a new template its sample values there.
- The themes' values are in `src/main/resources/mail/site-themes.json`, which
  `scripts/site-themes.mjs` writes from the storefront's theme files. Never edit it by hand. CI
  compares it with the storefront's `main`, so run the script after a theme changes there.
- A restaurant's SMTP password is stored encrypted and never returned, logged or put in task
  data. Its server must use TLS and may not be on a private network outside local development.

## Security audit log

Security-relevant actions go into the tenant's append-only `audit_events` table (KAN-176). Owners
read it at `GET /api/v1/audit-events`.

- To record an action, publish a `shared.security.AuditEvent` with Spring's
  `ApplicationEventPublisher` (or register it as a domain event on the aggregate). The action is
  upper snake case, such as `ROLE_GRANTED`; name the target by type and id. The listener writes
  the row synchronously, in the publisher's transaction, and adds the tenant, the signed-in actor,
  the client address, the user agent and the request id. Never put passwords, tokens or other
  secrets in an event.
- Sign-ins, lockouts, reused refresh tokens, password and role changes, disabled users and
  requests refused to a signed-in caller are already recorded. Anonymous refusals are not.
- What a customer pays or reads is recorded with the change: menu, location and choice prices
  (`MENU_PRICE_CHANGED`, old and new price), reviews added, hidden, shown or removed, removed
  printers and order-email settings (KAN-274, KAN-282). An event names a review by its rating,
  source and date, never by the reviewer.
- Rows are never updated or deleted: database triggers refuse it. Retention and archiving are
  future work (the future improvements epic).

## API conventions

These rules apply to every endpoint. [ADR 0012](docs/decisions/0012-api-conventions.md) records
the full rules and the reasoning.

- Everything under `/api/v1`. A breaking change gets `/api/v2` for the affected resources;
  additive changes stay in v1. Webhooks live under `/webhooks/{provider}`.
- Plural nouns in kebab-case: `/api/v1/locations/{locationId}/menu-items`. Actions that are not
  plain CRUD are sub-resources: `POST /api/v1/orders/{orderId}/refunds`.
- `GET` reads, `POST` creates (201 with `Location`), `PUT` replaces, `PATCH` uses JSON Merge
  Patch, `DELETE` returns 204.
- Status codes: 400 invalid request, 401 not signed in, 403 not allowed, 404 not found (also for
  another tenant's resource), 409 conflict or stale version, 422 business rule refused, 429 rate limited.
- JSON is camelCase with no envelope around successful responses. Unknown request properties are
  rejected and null properties are left out of responses. Ids are UUID strings, enums are
  `UPPER_SNAKE_CASE` strings, money is the shared `Money` type, written as
  `{"amount": "12.50", "currency": "USD"}`, other decimals are plain strings, and instants are
  ISO 8601 UTC with milliseconds. Local dates and times (`2026-12-18`, `09:30:00`) come with the
  IANA time zone in a separate property. `JsonConventionsTest` pins each rule.
- Errors are problem details with `type`, `title`, `status`, `detail`, `instance`, a stable `code`
  and, for validation, an `errors` list of field, code and message.
- Every list is paged with Spring Data's web support. A list endpoint takes a `Pageable`
  (documented with springdoc's `@ParameterObject`) and returns `PagedModel`, written as
  `{"content": [...], "page": {"size", "number", "totalElements", "totalPages"}}`. Clients send
  `?page=0&size=50&sort=createdAt,desc`; pages start at 0, the default size is 50 and larger sizes
  are capped at 100 (`spring.data.web.pageable.*`). `@PageableDefault` lowers only the default
  size; an endpoint that needs a lower maximum caps the size itself.
- Pass the `Pageable` through `SortAllowlist.of(...)` with the indexed properties the endpoint may
  sort by. Anything else is a 400, and the id is always added as the last sort key.
- Lists that grow without limit (orders, events) read with Spring Data `Window` and
  `ScrollPosition` in the repository. The web cursor format is added with the first endpoint that
  needs it, not before.
- A repository method that returns a collection takes a `Pageable`, `Limit` or `ScrollPosition`.
  A result that is small by nature, such as one row per weekday or a lookup by a capped list of
  ids, is marked `@BoundedResult("why")`; a list of filter values does not count as a cap. The architecture tests enforce this, so repositories extend Spring
  Data's `Repository` rather than `ListCrudRepository`, whose `findAll()` is unbounded.
- Editable resources return an `ETag`; updates require `If-Match`, with 428 when it is missing
  and 412 when it is stale. `IfMatch` in `shared.web` builds the tag from the entity's `@Version`
  and checks the header; a save that loses a race with another request answers 409
  `STALE_VERSION`.
- `POST` endpoints that create orders, payments or refunds require an `Idempotency-Key` header. A
  repeat with the same key returns the original result.
- Every request outside `/api/v1/platform/` and `/webhooks/` names its tenant in the `X-Tenant`
  header (or the storefront's registered domain). There is no fallback tenant. `TenantFilter`
  resolves it and binds it to `TenantContext` for the request, so code reads
  `TenantContext.require()`. Work outside a request, such as a job, binds its tenant with
  `try (var scope = TenantContext.open(tenantId))`.
- Filters are named query parameters; repeating one means any of the values. Ranges use `From`
  and `To` suffixes.
- A deprecated endpoint sends `Deprecation` and `Sunset` headers and keeps working for at least
  90 days.
- New endpoints are denied by default and open only to the roles that need them.
- The OpenAPI document in `docs/api/openapi.json` is the contract for the UI. `./mvnw verify`
  regenerates it from the running application, and CI fails when the committed copy is out of
  date, so commit it with the code that changes it. Describe each endpoint with `@Operation`,
  `@ApiResponse`, `@Schema` examples and `@SecurityRequirement`. Every operation already lists the
  shared 500; add each other error it can return with the `Problem` schema
  (`@Schema(implementation = ProblemSchema.class)`, media type `application/problem+json`).

## HTTP edge

`SecurityConfiguration` sets these for every response, so endpoints don't add them one by one.

- Security headers: HSTS for a year with subdomains (sent only over HTTPS), `nosniff`,
  `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer` and `Cache-Control: no-store`. The API's
  content security policy allows nothing (`default-src 'none'`). Only the API docs pages, when
  they are switched on, get a policy that lets them load their own scripts and styles.
- CSRF uses Spring Security's single-page-app setup. Responses set a readable `__Host-XSRF-TOKEN`
  cookie (and, until every web app reads that one, the same token under the old name `XSRF-TOKEN`),
  and every unsafe request without a bearer token, sign-up and sign-in included, must send the
  cookie's value back in the `X-XSRF-TOKEN` header, or it gets 403. A browser app calls
  `GET /api/v1/auth/csrf` once when it starts to get the cookie. Its page scripts must be able to
  read that cookie, and a `__Host-` cookie belongs to one host, so serve the API through the UI's
  own host. Requests with a bearer token skip the check.
- Rate limits ([ADR 0016](docs/decisions/0016-rate-limits-in-memory.md)) come from `dishpatch.rate-limit.policies` in `application.yml`: requests per period
  for one method and path, per client address and, when signed in, per user. Over the limit the
  answer is 429 with `Retry-After`. A story that adds a sensitive endpoint adds its policy there
  and lists the 429 in its OpenAPI annotations.
- Bot checks use Cloudflare Turnstile. Mark a handler `@RequiresTurnstile(action = "...")` (every
  request), with `value = AFTER_FAILED_SIGN_INS` to ask only once the client address has had refused
  sign-ins (or at every sign-in once `TURNSTILE_EVERY_SIGN_IN` is on), `value = GUEST_CHECKOUT` to
  ask guests at checkout once `TURNSTILE_GUEST_CHECKOUT` is on, or `value = OPERATOR_SIGN_IN` to ask
  operators once `TURNSTILE_OPERATOR_SIGN_IN` is on, and the browser sends the widget token in
  `X-Turnstile-Token`. A missing or refused token gets 400 `TURNSTILE_REQUIRED` or
  `TURNSTILE_FAILED`. A token counts only when the widget ran on a host in `CORS_ALLOWED_ORIGINS` or
  on the restaurant's own domain, and, if the widget sets an `action`, when it is this form's
  (`sign-up`, `sign-in`, `operator-sign-in`, `password-forgot`, `guest-order`,
  `guest-order-lookup`, `reservation`, `catering-inquiry`, `contact-message`). Cloudflare's test
  keys answer for a made-up site, so with them neither is checked. When Cloudflare can't be reached
  the answer is 503, unless `TURNSTILE_FAIL_OPEN` is on. Tests switch the checks off; `TurnstileIT`
  shows how to stub Cloudflare.
- CORS answers only the exact origins in `CORS_ALLOWED_ORIGINS`, comma-separated, with credentials
  and a preflight cached for an hour. An origin is a scheme, host and optional port, with no
  wildcard, path or trailing slash; anything else stops the application at startup. A new request
  or response header that the frontend needs must be added to the lists in
  `SecurityConfiguration`.
- The application believes `X-Forwarded-For` and `X-Forwarded-Proto` only from the addresses in
  `TRUSTED_PROXIES`. From anywhere else, those headers are ignored, so a client can't fake its
  address or pretend a plain HTTP request arrived over HTTPS.
- Responses name no server or framework version.

## Database conventions

These rules apply to every migration. [ADR 0011](docs/decisions/0011-database-conventions.md)
records the reasoning, and `SchemaConventionsIT` checks the rules a query can check.

- Flyway SQL files in `src/main/resources/db/migration`, named `V<number>__<description>.sql`.
- A new migration takes the next number above the highest on `main` (`V401`, `V402`, ...), with no
  number blocks per module. Flyway refuses a migration numbered below one a database has already
  applied, so a lower number merged later breaks every existing database. CI fails a pull request
  that adds a migration at or below the base branch's highest, or two migrations with one number;
  update from `main` and renumber, even after the review has passed. Never renumber a migration
  that is already on `main`. Migrations up to `V400` keep their old numbers. Run
  `scripts/check-migration-order.sh origin/main` before pushing to catch it early.
- Forward-only: no down migrations, and never edit a migration that has been applied anywhere. A
  bad migration is fixed by a new one. `scripts/check-migration-order.sh` fails a pull request
  that edits or removes a migration already on the base branch. The `migration-edit` label allows
  it, only for a migration that has never applied anywhere, such as one whose first deploy failed
  before it ran; re-run the CI job after adding the label.
- Changes that the running version would break on use expand and contract: add, write both,
  backfill, switch reads, then drop in a later release.
- Keep locks short on tables that hold rows. Statements that rewrite or scan a whole table while
  blocking writes go in steps:
  - Add a column as nullable, or with a constant default, never with a volatile default such as
    `now()` or `gen_random_uuid()`. Backfill existing rows in batches in a later migration.
  - Add a foreign key or `CHECK` with `NOT VALID`, then `VALIDATE CONSTRAINT` in a later migration,
    which checks the rows without blocking writes.
  - Make a column `NOT NULL` by first adding `CHECK (column IS NOT NULL) NOT VALID`, validating it,
    then `SET NOT NULL`, which uses the validated check instead of scanning the table.
  - Build an index on a large table with `CREATE INDEX CONCURRENTLY` in a migration of its own
    that starts with `-- flyway:executeInTransaction=false`. PostgreSQL refuses it inside any
    transaction, and Flyway wraps each SQL migration in one unless told not to. No migration uses
    it yet, and Flyway's PostgreSQL lock can make it wait forever
    (`spring.flyway.postgresql.transactional-lock`), so try the first one against a copy of the
    database before it merges.
  - Never change a column's type in place on a large table; add a new column and use expand and
    contract.
- Tables are plural `snake_case` (`orders`, `order_items`), columns `snake_case`.
- Constraint and index names use prefixes: `pk_`, `fk_`, `uq_`, `ck_`, `ix_`, for example
  `fk_order_items_order_id`.
- Primary keys are UUIDv7. Every tenant-owned table has a non-null `tenant_id` with a foreign key
  and an index that starts with `tenant_id`. A foreign key between two tenant-owned tables carries
  the tenant: `(tenant_id, menu_id) references menus (tenant_id, id)`, so the referenced table
  also has `unique (tenant_id, id)`.
- Entities extend `AuditedEntity`, which maps the UUIDv7 `id` (generated by Hibernate on first
  save) and the read-only `created_at` and `updated_at` columns. Tenant-owned entities extend
  `TenantOwnedEntity` instead: Hibernate stamps `tenant_id` from `TenantContext` on insert, adds
  it to every HQL, JPQL and Criteria query, and refuses to change it. Native SQL is not filtered
  by Hibernate, so it goes through `TenantJdbc` (below). An entity that belongs to no tenant says why with
  `@GlobalEntity("...")`; an ArchUnit rule fails the build for an entity that does neither.
- Tenant-owned data needs a bound tenant before its transaction starts, because Hibernate fixes a
  session's tenant when the session opens. A repository call with no tenant, or inside a
  transaction started for another tenant, throws.
- Raw SQL in a module goes through `TenantJdbc`, never `JdbcClient` or `JdbcTemplate` (an ArchUnit
  rule checks it). The SQL compares `tenant_id = :tenantId`, which the helper binds to the current
  tenant, and passes every other value as a named parameter; binding `:tenantId` yourself throws.
  Keep any `OR` inside parentheses, never write `tenant_id`, and give each raw query a cross-tenant
  test, because the helper checks that the predicate is present, not how it is combined. Native
  queries in a module (`@NativeQuery`, `@Query(nativeQuery = true)`, `@NamedNativeQuery`,
  `createNative...`) and direct `DataSource` or `java.sql` use fail the same rules, because
  Hibernate does not add the tenant to them. System work that belongs to no tenant, such as a
  nightly cleanup of expired rows, uses `TenantJdbc.acrossTenants(...)`, which runs only while no
  tenant is bound; keep it to rows no tenant can still use, and test it.
- The database holds each connection to the bound tenant with row-level security (KAN-181), a second
  guard behind the two above. A migration that creates a table with a required `tenant_id` ends with
  `CALL isolate_tenant_rows('the_table');`, and a view is created `WITH (security_invoker = true)`;
  `SchemaConventionsIT` checks both. See [row-level security](docs/security/row-level-security.md).
- The database enforces what it can: `NOT NULL`, `CHECK` for states and amounts, unique
  constraints, foreign keys.
- States are `text` with a `CHECK`, never a PostgreSQL `ENUM`. The stored values are the Java enum's
  constant names (`'ACTIVE'`, `'SUSPENDED'`), so `@Enumerated(EnumType.STRING)` maps them with no
  converter. Every foreign key says
  `ON DELETE RESTRICT`, or `CASCADE` for true child rows; never into financial records.
- Money columns are `numeric(12,2)` unless a different scale is stated. Times are `timestamptz`.
  Every table has `created_at` and `updated_at`, kept by the shared `set_updated_at()` trigger;
  aggregates edited concurrently have a `version` column.
- Index every foreign key and every column used to filter or sort a large query. Long index builds
  use `CREATE INDEX CONCURRENTLY` in their own migration.
- The application's login can't delete rows it never deletes: financial records, order history,
  operator accounts, print history and the platform audit log (V545, KAN-288). New tables still
  get `DELETE` from V24's default privileges, so a new table of that kind gets a migration that
  revokes it, and `RuntimeLoginIT`'s protected list gets the table. A test that clears such a table
  does it as the schema owner (`SchemaOwner` in the test support).

## Testing

Tests are written with the code, in the same pull request. From most to fewest:

| Layer | What it proves | Tools | Suffix |
| --- | --- | --- | --- |
| Unit | Domain rules: pricing, rounding, coupons, loyalty, state machines | JUnit Jupiter, AssertJ | `*Test` |
| Golden scenario | Business outcomes match the legacy results or an approved change ([ADR 0010](docs/decisions/0010-verification-strategy.md), [ADR 0015](docs/decisions/0015-golden-scenarios-without-capture.md)) | JUnit Jupiter `@ParameterizedTest` with `@CsvSource`, `@CsvFileSource` or `@MethodSource` | `*ScenarioTest` |
| Slice | One layer with Spring, such as a controller with `@WebMvcTest` | Spring Boot test slices | `*Test`, or `*IT` with a database |
| Integration | Repositories, SQL, migrations, transactions, background tasks, messaging | Testcontainers PostgreSQL and MQTT | `*IT` |
| API and contract | Status codes, payloads and problem responses match the OpenAPI contract | MockMvc | `*IT` |
| API end-to-end | A card's endpoints work from outside: real HTTP to the running application, the CSRF cookie, bearer tokens, the tenant header, emails sent by the background tasks | `RestTestClient` on a random port, `ApiE2eTest` and `ApiSession` in `dev.manish.dishpatch.e2e` | `*E2eIT` |
| Architecture | Module boundaries, layering, coding rules | ArchUnit | `*Test` |

- Definition of done for every card that changes behaviour or the API: JUnit tests for its logic
  (unit or slice tests, `*Test`), and an API end-to-end test (`*E2eIT`) for each endpoint it adds
  or changes, covering the main journey and its most important refusals. Edge cases stay in the
  faster unit and MockMvc tests, so the end-to-end tests do not repeat them. Documentation and
  planning cards need neither.
- Every controller test ends with `.andExpect(matchesContract())` from `OpenApiContract`. It fails
  when the route, method or status is missing from `docs/api/openapi.json`, or when the body does
  not match the documented schema. End-to-end tests send every request through `ApiSession`,
  which checks each response, errors included, the same way.
- Test method names follow `methodName_condition_expectedResult`, for example
  `placeOrder_emptyCart_throwsEmptyCartException`. For HTTP tests the method is the verb:
  `get_anonymous_isForbidden`.
- One behaviour per test, arranged as given, when, then.
- When a story builds an area the legacy backend had, check its rows in the
  [legacy test triage](docs/verification/legacy-test-triage.md) and write tests for what they
  keep, and add the area's test for its rows in the
  [golden scenarios](docs/verification/golden-scenarios.md). A test that expects a business
  outcome (an amount, a state, points or a time) other than the legacy one points to its approved
  entry in the
  [business-rules decision log](docs/verification/business-rules-log.md).
- Controller methods have names that say what they do (`getProfile`, `listAuditEvents`), never a
  bare verb such as `get`, `list`, `create`, `update`, `delete`, `patch`, `put`, `post` or `search`:
  springdoc turns them into the contract's operation ids, and generic names collide as `get_1`,
  `get_2`. `ApiOperationIdsTest` checks this.
- Every new endpoint goes into `AuthorizationMatrixIT` with the callers it lets through, signed in
  and anonymous. An endpoint that reads a body also gets a sample body that passes validation.
  Method security runs after validation, so an invalid sample would turn a missing role into a
  400 and hide it.
- A card that touches authentication, sessions, input validation, secrets, tenant isolation or
  authorization adds or updates its rows in the
  [go-live security checklist](docs/security/go-live-checklist.md), each with the test that
  proves it.
- Integration tests use a real PostgreSQL in Testcontainers, never an in-memory database.
- Every endpoint that reads a tenant-owned resource by id adds a case to `CrossTenantIT`: both
  tenants of `TwoTenants` get the same data, and the other tenant gets 404 for the owner's id.
  Endpoints that stream or export a tenant's data (live feeds, CSV exports) and outbox handlers
  add their own cross-tenant test in the story that builds them.
- Mockito only at boundaries you do not own. External HTTP providers are stubbed at the HTTP level.
- Time, randomness and ids are injected so tests repeat. No `Thread.sleep`; use Awaitility.
- Every bug fix starts with a failing test.
- A golden scenario's expected value changes only through the business-rules decision log, never
  to make a test pass.
- A golden scenario that expects something other than the legacy result carries
  `@Tag("corrected-expectation")` and names its decision log entry in its display name. Surefire
  runs these in their own execution, and CI shows them as the "Corrected scenarios" check next to
  the "Test results" check.
- Never skip, disable or weaken a test to get a green build. A flaky test is fixed, or quarantined
  with a Jira ticket the same day.
- The build enforces 80% line and 70% branch coverage overall, 90% line coverage for the
  pricing, payment, loyalty and order domain packages, and 90% line and 80% branch coverage for
  each identity, platform and tenancy package. The SonarCloud quality gate requires 80%
  coverage on new code.

## Code quality tools

Each tool owns one job, so findings do not overlap or contradict each other.

| Tool | Owns | Blocks a merge |
| --- | --- | --- |
| Spotless and Checkstyle | Formatting and Google Java Style | Yes, `./mvnw verify` fails |
| Error Prone | Common Java bug patterns, at compile time | Yes, compilation fails |
| ArchUnit | Module boundaries and layering ([ADR 0002](docs/decisions/0002-modular-monolith.md)) | Yes, `./mvnw verify` fails |
| Trivy | Known vulnerabilities with a fix available in the container image | Yes, CI job fails |
| SonarCloud | Quality gate on new code: coverage, duplication, reliability, security | Yes |
| DeepSource | Review comments on pull requests, secret scanning, coverage history | No |
| CodePeel | Review comments on pull requests: design, correctness and the rules in this guide | No |
| PR-Agent | Fallback review on request, when CodePeel does not review | No |

- Style belongs to Checkstyle. DeepSource style findings are turned off so the two never disagree,
  CodePeel ignores formatting by default, and `.pr_agent.toml` tells PR-Agent not to comment on
  formatting or style.
- CodePeel's pre-merge check (`codepeel/premerge`) is required on `main` through the
  `Third-party reviews` check, so a CodePeel finding blocks the merge until it is fixed. Fix
  findings by hand in the same pull request;
  `.codepeel.yml` turns off CodePeel's own fix and test pull requests, and any that appear are
  closed unmerged. PR-Agent is advisory. Answer or resolve both bots' comments like any other
  review comment, since conversation resolution is required before merge.
- PR-Agent runs in `.github/workflows/pr-agent.yml` with the provider key from the
  `DEEPSEEK_API_KEY` repository secret. The `PR_AGENT_MODEL` and `PR_AGENT_FALLBACK_MODELS`
  repository variables choose the model without a commit; another provider also needs its key
  secret added to the workflow. PR-Agent never runs on its own: the owner or a collaborator
  comments `/review` on the pull request, or runs the workflow with the pull request number, when
  CodePeel has not reviewed it.
- Both services read the same JaCoCo report. Coverage exclusions live in two places that must match:
  `sonar.coverage.exclusions` and the `jacoco-maven-plugin` excludes in `pom.xml`.
- Analysis exclusions live in `sonar.exclusions` in `pom.xml`, `exclude_patterns` in
  `.deepsource.toml` and `[ignore]` in `.pr_agent.toml`, and must match, with two exceptions.
  PR-Agent still reviews Flyway migrations, because the static analyzers cannot parse them.
  `sonar.exclusions` leaves out `target/**`, because the SonarCloud Maven scanner only reads the
  source directories and never build output.
- Fix a finding in the code wherever possible. When a finding is a false positive, mark it in the
  tool that raised it, with a short reason.

## Architecture decisions

- Decisions that are hard to reverse, or that a new contributor would ask "why?" about, are
  recorded as ADRs in [`docs/decisions/`](docs/decisions/README.md).
- Copy [`docs/decisions/template.md`](docs/decisions/template.md) to the next free number, for
  example `0007-outbox-delivery.md`, and add it to the index.
- An accepted ADR is not rewritten. A later decision supersedes it with a new ADR, and the old one
  is marked "Superseded by ADR n".

## Branches, commits and pull requests

- Branches: `feat/KAN-123-short-name`, `fix/KAN-123-short-name`, `chore/KAN-123-short-name`,
  `docs/KAN-123-short-name`.
  Lowercase, hyphen-separated, always with the Jira key.
- [Conventional Commits](https://www.conventionalcommits.org/): `feat(order): add coupon validation`.
  Types: `feat`, `fix`, `refactor`, `test`, `docs`, `build`, `ci`, `chore`.
- Subject in the imperative, 72 characters at most; body explains why.
- One logical change per pull request, ideally under 400 changed lines; reference the Jira key in
  the title, e.g. `KAN-42`.
- Fill in the pull request template: summary, Jira key, how it was tested, and the Simplicity First,
  migration, security and API checklists. Tick the box that applies in each checklist.
- Pull requests are squash-merged through the merge queue once CI and the SonarCloud quality gate
  pass and the review rules in [branch protection](docs/operations/branch-protection.md) are met.
  `.github/CODEOWNERS` names the reviewers.
- Bugs and feature requests use the issue forms. Security problems go through private vulnerability
  reporting, never a public issue.
