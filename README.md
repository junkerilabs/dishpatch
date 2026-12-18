# dishpatch

[![CI](https://github.com/manishshres/dishpatch/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/manishshres/dishpatch/actions/workflows/ci.yml)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=manishshres_dishpatch&metric=alert_status)](https://sonarcloud.io/summary/new_code?id=manishshres_dishpatch)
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
| Database | PostgreSQL, with Flyway migrations |
| Testing | JUnit Jupiter 6, AssertJ, Mockito, Testcontainers 2, ArchUnit |
| Code quality | Spotless (google-java-format), Checkstyle (Google Java Style), Error Prone, ArchUnit, JaCoCo, SonarCloud, DeepSource |
| CI | GitHub Actions |

## Getting started

### Prerequisites

- JDK 21 (Eclipse Temurin recommended)
- Docker, for integration tests that start PostgreSQL with Testcontainers

Maven does not need to be installed; the wrapper downloads the pinned version.

### Build and test

```bash
./mvnw verify
```

This checks formatting, runs Checkstyle and Error Prone, runs the tests and enforces the coverage floor
(80% lines and 70% branches overall, and 90% lines in the pricing, payment, loyalty and
order domain packages). Reports are written to `target/site/jacoco/` (HTML and `jacoco.xml`).

### Format code

```bash
./mvnw spotless:apply
```

### Run locally

```bash
./mvnw spring-boot:run
```

Local configuration goes in `src/main/resources/application-local.yml`, which Git ignores.
Never commit credentials; use environment variables or the ignored local profile.

## Project layout

```
src/main/java/dev/manish/dishpatch   application code, packaged by feature
src/test/java/dev/manish/dishpatch   unit tests (*Test) and integration tests (*IT)
config/checkstyle                    Checkstyle rules and suppressions
docs/operations                      runbooks: branch protection, dependency scanning, tokens
.github/workflows                    CI pipeline
```

## Quality gates

Every pull request must pass the `Build, test and analyze` CI job and the SonarCloud quality
gate before it can be squash-merged into `main`. DeepSource reviews pull requests and scans for
secrets. See [CONTRIBUTING.md](CONTRIBUTING.md#code-quality-tools) for which tool owns which check.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) for coding standards, package layout, testing
expectations and the commit and pull request process.

## Security

Please do not report security vulnerabilities in public issues. Use GitHub's private
vulnerability reporting under the repository's **Security** tab.

## License

Released under the [MIT License](LICENSE).
