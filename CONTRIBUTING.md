# Contributing

This service follows [Google Java Style](https://google.github.io/styleguide/javaguide.html),
enforced by Spotless (google-java-format) and Checkstyle (`config/checkstyle/google_checks.xml`).
`./mvnw verify` must pass before a pull request is opened.

## Toolchain

- Java 21 (Temurin), Maven via `./mvnw`, Spring Boot 4.2 ([ADR 0003](docs/decisions/0003-spring-boot-4.md)).
- `./mvnw spotless:apply` formats the code. Do not hand-format.
- `./mvnw verify` runs formatting check, Checkstyle, Error Prone, unit and integration tests,
  architecture tests, and coverage.
- Main sources compile with `-Werror`: fix a compiler or Error Prone warning, do not suppress it.
  If a check is wrong for this codebase, disable it in `pom.xml` with a comment giving the reason.
- Error Prone needs access to internal javac packages; `.mvn/jvm.config` grants it, so always
  build through `./mvnw`.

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
- Application services own `@Transactional` boundaries. Controllers, domain classes and
  repositories never do.
- Entities never leave the service layer. APIs use records as DTOs.
- Use constructor injection only (no field `@Autowired`). Make classes `final` where possible.
- Configuration goes through typed `@ConfigurationProperties` records, not scattered `@Value`.

## Naming

- Classes `UpperCamelCase`, methods and fields `lowerCamelCase`, constants `UPPER_SNAKE_CASE`.
- Suffixes by role: `OrderController`, `OrderService`, `OrderRepository`, `CreateOrderRequest`,
  `OrderResponse`, `OrderNotFoundException`.
- REST paths are plural nouns in kebab-case: `/api/v1/menu-items/{id}`.
- JSON fields are `lowerCamelCase` (the Jackson default). Database tables and columns are `snake_case`.

## Code rules

- Money is `BigDecimal` with an explicit `RoundingMode`. Never `double` or `float`.
- Times are `Instant` in UTC at the edges and `java.time` types everywhere.
- Prefer immutability: records, `List.copyOf`, no setters on value types.
- `Optional` is a return type only, never a field or parameter.
- No `null` returns from public methods of services; return `Optional` or throw.
- Throw domain exceptions; map them to HTTP responses in one `@RestControllerAdvice`.
- Log with SLF4J placeholders, never string concatenation; never log secrets or card data.
- Public classes and methods outside tests carry Javadoc that says why, not what.

## Testing

- JUnit 5 and AssertJ. Mockito only at boundaries you do not own.
- Unit tests: `*Test`. Integration tests with Testcontainers PostgreSQL: `*IT`.
- Test names describe behavior: `createOrder_rejectsEmptyCart`.
- New code needs tests. The build enforces 80% line and 70% branch coverage, and the
  SonarCloud quality gate requires 80% coverage on new code.

## Code quality tools

Each tool owns one job, so findings do not overlap or contradict each other.

| Tool | Owns | Blocks a merge |
| --- | --- | --- |
| Spotless and Checkstyle | Formatting and Google Java Style | Yes, `./mvnw verify` fails |
| Error Prone | Common Java bug patterns, at compile time | Yes, compilation fails |
| ArchUnit | Module boundaries and layering ([ADR 0002](docs/decisions/0002-modular-monolith.md)) | Yes, `./mvnw verify` fails |
| SonarCloud | Quality gate on new code: coverage, duplication, reliability, security | Yes |
| DeepSource | Review comments on pull requests, secret scanning, coverage history | No |

- Style belongs to Checkstyle. DeepSource style findings are turned off so the two never disagree.
- Both services read the same JaCoCo report. Coverage exclusions live in two places that must match:
  `sonar.coverage.exclusions` and the `jacoco-maven-plugin` excludes in `pom.xml`.
- Analysis exclusions also live in two places that must match: `sonar.exclusions` in `pom.xml` and
  `exclude_patterns` in `.deepsource.toml`.
- Fix a finding in the code wherever possible. When a finding is a false positive, mark it in the
  tool that raised it, with a short reason.

## Commits and pull requests

- [Conventional Commits](https://www.conventionalcommits.org/): `feat(order): add coupon validation`.
- Subject in the imperative, 72 characters at most; body explains why.
- One logical change per pull request; reference the Jira key in the title, e.g. `KAN-42`.
- Fill in the pull request template: summary, Jira key, how it was tested, and the migration,
  security and API checklists. Tick the box that applies in each checklist.
- Pull requests are squash-merged once CI and the SonarCloud quality gate pass and the review rules in
  [branch protection](docs/operations/branch-protection.md) are met. `.github/CODEOWNERS` names the
  reviewers.
- Bugs and feature requests use the issue forms. Security problems go through private vulnerability
  reporting, never a public issue.
