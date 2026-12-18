# Contributing

This guide sets the conventions every change follows. It builds on
[Google Java Style](https://google.github.io/styleguide/javaguide.html), enforced by Spotless
(google-java-format) and Checkstyle (`config/checkstyle/google_checks.xml`), and on common Spring
Boot practice. `./mvnw verify` must pass before a pull request is opened.

When a rule here and the code disagree, fix the code or change the rule in the same pull request.
A rule that cannot be checked by a tool is checked in review.

## Toolchain

- Java 21 (Temurin), Maven via `./mvnw`, Spring Boot 4.2 ([ADR 0003](docs/decisions/0003-spring-boot-4.md)).
- `./mvnw spotless:apply` formats the code. Do not hand-format.
- `./mvnw verify` runs formatting check, Checkstyle, Error Prone, unit and integration tests,
  architecture tests, and coverage.
- Main sources compile with `-Werror`: fix a compiler or Error Prone warning, do not suppress it.
  If a check is wrong for this codebase, disable it in `pom.xml` with a comment giving the reason.
- Error Prone needs access to internal javac packages; `.mvn/jvm.config` grants it, so always
  build through `./mvnw`.
- No Lombok, WebFlux, Redis or Kafka. The Maven Enforcer plugin rejects them. Add a dependency
  only when the platform or an existing dependency cannot do the job, and say why in the pull request.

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
  shared/           money, time, errors, tenancy, outbox, security, observability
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
  in record compact constructors.
- Configuration goes through typed `@ConfigurationProperties` records, not scattered `@Value`.
- Public classes and methods outside tests carry Javadoc that says why, not what.

## Money and time

- Money is a value object wrapping `BigDecimal` with an explicit currency and scale. Never `double`
  or `float` for money, in code, JSON or the database.
- Every division or scale change states its `RoundingMode`. Never rely on a default.
- Time is `Instant` in code and `timestamptz` in the database, always UTC. Business hours use
  `LocalTime` with the location's `ZoneId`.
- Inject a `Clock` and read the time from it, so tests control time. Never call `Instant.now()` directly.

## Errors

- Business failures are specific domain exceptions, for example `CouponLimitReachedException`.
  Never throw `RuntimeException`, `Exception` or `Throwable` directly (ArchUnit rejects it).
- Each module declares its error codes in one enum that implements `shared.error.ErrorCode`
  (`UPPER_SNAKE_CASE` name, HTTP status, fixed title) and registers it with an `ErrorCodeSet`
  bean: `ErrorCodeSet.of(MenuErrorCode.class)`. Startup fails if two modules use the same code.
  A released code never changes, because clients branch on it.
- Domain exceptions extend `shared.error.DomainException` and pass their code and a detail. The
  detail is returned to the caller, so it never holds secrets, personal data or the rejected
  value. Do not put `@ResponseStatus` on exceptions (ArchUnit rejects it).
- `shared.api.GlobalExceptionHandler` turns every exception into an RFC 9457 problem
  (`application/problem+json`) with `type` (`/problems/{code-in-kebab-case}`), `title`,
  `status`, `detail`, `instance`, `code` and `requestId`. Controllers do not build error
  responses themselves. Spring MVC's own errors keep their status and get a platform code, for
  example `NOT_FOUND` or `METHOD_NOT_ALLOWED`.
- Unexpected errors return a generic 500 (`INTERNAL_ERROR`) with the request id only. The stack
  trace goes to the logs only. A request that times out waiting for a database connection gets
  503 (`SERVICE_UNAVAILABLE`) with `Retry-After`.
- Security refusals and failures outside the controllers (a filter, the error page) are problems
  too, written by the security configuration and `ProblemErrorController`.
- The OpenAPI document lists every code in the `Problem` schema and its `x-error-codes`
  extension, and gives every operation the shared problem responses (see API contract).
- Do not catch an exception unless you handle it. No empty catch blocks, and no catch that only
  logs and rethrows.

## Validation

- Request DTOs are records in the module's `api` package, named `...Request`, validated with Bean
  Validation: `@Valid @RequestBody` on the body, constraint annotations on query, path and header
  parameters. Nested objects and list elements need `@Valid` too.
- Shared rules live in `shared.validation`: `@Slug`, `@PhoneNumber` (E.164), `@MoneyAmount`
  (`BigDecimal`, at most 10 whole digits and 2 decimals, not negative unless `allowNegative`) and
  `@TimeRange` on a type that implements `RangeBounds`. Write a new shared constraint there
  rather than repeating a pattern in several modules.
- Every string field of a request DTO has an upper length: `@Size(max = ...)`, or a constraint
  marked `@BoundedLength` such as `@Slug` (ArchUnit checks this).
- Strings are trimmed on the way in: JSON body strings by a Jackson module, query, path and header
  values by a binder. Mark a body field `@KeepWhitespace` only when the spaces matter, such as a
  password. Nothing else is changed: free text is stored as sent and escaped where it is shown,
  never sanitised on input.
- A failure is a 400 `VALIDATION_FAILED` problem with an `errors` list. Each entry has `field`
  (`lines[0].quantity`, or the parameter name), `code` (the constraint's simple name, such as
  `NotBlank`, plus `TypeMismatch` for an unconvertible value and `NotNull` for a missing
  parameter) and `message`. Entries are sorted by field and never repeat the rejected value.
- Validation messages are the constraint's English default. Clients show their own text per code
  where they need to.

## Request size and webhooks

- Request bodies are limited to `dishpatch.http.request-body.max-size` (100 KB). A larger body is
  a 413 `PAYLOAD_TOO_LARGE` problem, whether it declares its length or is sent in chunks. A route
  that really needs a different limit gets its own entry under
  `dishpatch.http.request-body.routes`; don't raise the default.
- Headers are limited to 8 KB by the server. Multipart parsing is off, because files go straight
  to object storage on signed upload links.
- Webhook controllers live in the module's `api.webhook` package and take the body as
  `@RequestBody byte[]`. Check the sender's signature over those exact bytes with
  `WebhookSignatures` before parsing them. No other controller reads a raw body (ArchUnit checks
  both).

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
- Work that runs outside a request (outbox relays, scheduled jobs) runs inside
  `CorrelationId.callWith(...)` with the id stored on the job, so its logs join the request that
  started it.
- Never log secrets, tokens, passwords, card data or personal data (names, emails, phone numbers,
  addresses). Log an id instead. `SensitiveDataMasker` masks recognisable secrets, cards, emails
  and phone numbers in every string value as a safety net; it is not a licence to log them.
- One completion line is logged per request (`method`, matched `route`, `status`,
  `durationMs`). Do not add per-request access logging elsewhere.
- `ERROR` is for something an operator must act on, `WARN` for something unexpected that the system
  handled, `INFO` for business events, `DEBUG` for diagnosis.

## Transactions and persistence

- `@Transactional` sits on application services, never on controllers, domain classes or
  repositories (ArchUnit rejects it). Read-only methods use `@Transactional(readOnly = true)`.
- No external HTTP calls inside a database transaction. They go through the outbox.
- JPA for aggregates that are loaded and changed as a whole. `JdbcClient` with plain SQL for
  reports, exports, outbox polling and bulk updates.
- Fetch plans are explicit; no N+1 queries.
- `spring.jpa.hibernate.ddl-auto` is `validate` everywhere. Hibernate never changes the schema.

## API conventions

These rules apply to every endpoint. The API conventions ADR in `docs/decisions/` records the
reasoning.

- Everything under `/api/v1`. A breaking change gets `/api/v2` for the affected resources;
  additive changes stay in v1. Webhooks live under `/webhooks/{provider}`.
- Plural nouns in kebab-case: `/api/v1/locations/{locationId}/menu-items`. Actions that are not
  plain CRUD are sub-resources: `POST /api/v1/orders/{orderId}/refunds`.
- `GET` reads, `POST` creates (201 with `Location`), `PUT` replaces, `PATCH` uses JSON Merge
  Patch, `DELETE` returns 204.
- Status codes: 400 invalid request, 401 not signed in, 403 not allowed, 404 not found (also for
  another tenant's resource), 409 conflict or stale version, 422 business rule refused, 429 rate limited.
- JSON is camelCase with no envelope around successful responses. Unknown request properties are
  rejected. Ids are UUID strings, enums are `UPPER_SNAKE_CASE` strings, money is
  `{"amount": "12.50", "currency": "USD"}`, times are ISO 8601 UTC with milliseconds.
- Errors are problem details with `type`, `title`, `status`, `detail`, `instance`, a stable `code`
  and, for validation, an `errors` list of field, code and message (see Validation).
- Lists that grow (orders, events) use cursor pagination: `?limit=50&cursor=...` with `nextCursor`
  in the response. Offset pagination only for small admin lists. Sorting uses `sort=createdAt,desc`
  from an allow-list.
- Take paging and sorting as handler parameters from `shared.paging`: `CursorPageRequest` or
  `OffsetPageRequest`, and `SortOrder` with `@SortableBy` listing only indexed properties. Return
  `CursorPage` or `OffsetPage`. Page sizes default to 50 and are capped at 100; `@PageSize` can
  only narrow them for one endpoint.
- Cursor queries fetch `fetchSize()` rows (one more than the page) and build the page with
  `CursorPage.of`, so no count query is needed. The id is always the last sort key.
- A repository method that returns a collection takes a `Pageable`, `Limit`, `ScrollPosition`, a
  page request or a collection of keys. A result that is small by nature, such as one row per
  weekday, is marked `@BoundedResult("why")`. The architecture tests enforce this, so repositories
  extend Spring Data's `Repository` rather than `ListCrudRepository`, whose `findAll()` is
  unbounded.
- Editable resources return an `ETag`; updates require `If-Match` and return 412 when stale.
- `POST` endpoints that create orders, payments or refunds require an `Idempotency-Key` header. A
  repeat with the same key returns the original result.
- New endpoints are denied by default and open only to the roles that need them.

## API contract

The OpenAPI document is the contract the new UI builds against. `docs/api/README.md` describes
how it is published and how to generate a client from it.

- Every operation under `/api` has a `summary`, an `operationId` and a tag, and every request
  and success response body has a schema and an example complete enough to mock. A response
  without a body, such as 204, needs no example. `OpenApiContractIT` fails the build otherwise.
- Declare only the operation's own outcomes. The 400, 403, 404 (paths with a variable), 413 and
  415 (operations with a body) and `default` problem responses, and the `X-Request-Id` header,
  are added to every operation from shared components. Declare one yourself only to say
  something more specific, for example which resource a 404 is about.
- Operations need a bearer token by default. An endpoint that is public by design says so with
  an empty `@SecurityRequirements`, so no endpoint becomes public in the contract by accident.
- `docs/api/openapi.json` is committed and must match what the application serves. After
  changing an endpoint, run `./mvnw verify -Dopenapi.update=true`, review the diff, commit it
  and add the change to `docs/api/CHANGELOG.md` under Unreleased.
- Every MockMvc response under `/api/` is checked against `docs/api/openapi.json`, so a handler
  that returns an undeclared status, header or body fails its own tests. Requests to paths that
  are deliberately outside the contract use `.with(notInPublishedContract())`.
- The API contract workflow fails a pull request that breaks the contract for existing clients.
  An intended break needs the `api-breaking-change` label and a changelog entry; see
  `docs/api/README.md`.
- Webhooks under `/webhooks` are a provider's contract, not the UI's, and are left out of the
  document.

## Database conventions

These rules apply to every migration. The database conventions ADR in `docs/decisions/` records
the reasoning.

- Flyway SQL files in `src/main/resources/db/migration`, named `V<number>__<description>.sql`.
- Forward-only: no down migrations, and never edit a migration that has been applied anywhere. A
  bad migration is fixed by a new one.
- Changes that the running version would break on use expand and contract: add, write both,
  backfill, switch reads, then drop in a later release.
- Tables are plural `snake_case` (`orders`, `order_items`), columns `snake_case`.
- Constraint and index names use prefixes: `pk_`, `fk_`, `uq_`, `ck_`, `ix_`, for example
  `fk_order_items_order_id`.
- Primary keys are UUIDv7. Every tenant-owned table has a non-null `tenant_id` with a foreign key
  and an index that starts with `tenant_id`.
- The database enforces what it can: `NOT NULL`, `CHECK` for states and amounts, unique
  constraints, foreign keys.
- Money columns are `numeric(12,2)` unless a different scale is stated. Times are `timestamptz`.
  Every table has `created_at` and `updated_at`; aggregates edited concurrently have a `version` column.
- Index every foreign key and every column used to filter or sort a large query. Long index builds
  use `CREATE INDEX CONCURRENTLY` in their own migration.

## Testing

Tests are written with the code, in the same pull request. From most to fewest:

| Layer | What it proves | Tools | Suffix |
| --- | --- | --- | --- |
| Unit | Domain rules: pricing, rounding, coupons, loyalty, state machines | JUnit Jupiter, AssertJ | `*Test` |
| Slice | One layer with Spring, such as a controller with `@WebMvcTest` | Spring Boot test slices | `*Test`, or `*IT` with a database |
| Integration | Repositories, SQL, migrations, transactions, outbox, messaging | Testcontainers PostgreSQL and MQTT | `*IT` |
| API and contract | Status codes, payloads and problem responses match the OpenAPI contract | MockMvc | `*IT` |
| Architecture | Module boundaries, layering, coding rules | ArchUnit | `*Test` |

- Test method names follow `methodName_condition_expectedResult`, for example
  `placeOrder_emptyCart_throwsEmptyCartException`. For HTTP tests the method is the verb:
  `get_anonymous_isForbidden`.
- One behaviour per test, arranged as given, when, then.
- Integration tests use a real PostgreSQL in Testcontainers, never an in-memory database.
- Mockito only at boundaries you do not own. External HTTP providers are stubbed at the HTTP level.
- Time, randomness and ids are injected so tests repeat. No `Thread.sleep`; use Awaitility.
- Every bug fix starts with a failing test.
- Never skip, disable or weaken a test to get a green build. A flaky test is fixed, or quarantined
  with a Jira ticket the same day.
- The build enforces 80% line and 70% branch coverage overall and 90% line coverage for the
  pricing, payment, loyalty and order domain packages. The SonarCloud quality gate requires 80%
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
| CodeRabbit | Review comments on pull requests: design, correctness and the rules in this guide | No |

- Style belongs to Checkstyle. DeepSource style findings are turned off so the two never disagree,
  and `.coderabbit.yaml` tells CodeRabbit not to comment on formatting or style.
- CodeRabbit is advisory. Answer or resolve its comments like any other review comment, since
  conversation resolution is required before merge; it never decides whether a change can merge.
- Both services read the same JaCoCo report. Coverage exclusions live in two places that must match:
  `sonar.coverage.exclusions` and the `jacoco-maven-plugin` excludes in `pom.xml`.
- Analysis exclusions live in `sonar.exclusions` in `pom.xml`, `exclude_patterns` in
  `.deepsource.toml` and `path_filters` in `.coderabbit.yaml`, and must match, with two exceptions.
  CodeRabbit still reviews Flyway migrations, because the static analyzers cannot parse them.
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

- Branches: `feature/KAN-123-short-name`, `fix/KAN-123-short-name`, `chore/KAN-123-short-name`.
  Lowercase, hyphen-separated, always with the Jira key.
- [Conventional Commits](https://www.conventionalcommits.org/): `feat(order): add coupon validation`.
  Types: `feat`, `fix`, `refactor`, `test`, `docs`, `build`, `ci`, `chore`.
- Subject in the imperative, 72 characters at most; body explains why.
- One logical change per pull request, ideally under 400 changed lines; reference the Jira key in
  the title, e.g. `KAN-42`.
- Fill in the pull request template: summary, Jira key, how it was tested, and the migration,
  security and API checklists. Tick the box that applies in each checklist.
- Pull requests are squash-merged once CI and the SonarCloud quality gate pass and the review rules in
  [branch protection](docs/operations/branch-protection.md) are met. `.github/CODEOWNERS` names the
  reviewers.
- Bugs and feature requests use the issue forms. Security problems go through private vulnerability
  reporting, never a public issue.
