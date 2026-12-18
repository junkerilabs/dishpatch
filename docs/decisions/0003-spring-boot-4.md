# 3. Spring Boot 4.2 instead of 3.5

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-18 (applies to all stories)

## Context

The approved blueprint named Spring Boot 3.5. Before any business code existed, the decision
was made to start on the current major line instead, Spring Boot 4.2.x, so the project does not
begin with a framework upgrade already owed. At the time of this record the latest release is
4.2.1.

## Decision

Build on Spring Boot 4.2.x (the starter parent pins the exact patch release in `pom.xml`).
Nothing else in the blueprint changes: Java 21, Spring MVC on virtual threads, JPA with
JdbcClient for SQL, Flyway, Spring Security with jjwt, PostgreSQL 17 with PostGIS, the modular
monolith of ADR 0002, and no WebFlux, Redis, Kafka or Lombok.

### What comes with it

| Area | On Boot 3.5 | On Boot 4.2.1 | Effect here |
| --- | --- | --- | --- |
| Spring Framework | 6.2 | 7.1 | Same programming model for MVC, transactions and `JdbcClient` |
| Spring Security | 6.5 | 7.2 | Lambda DSL only, which the code already uses |
| Jakarta EE | 10 | 11 | `jakarta.*` packages, no code change |
| Hibernate ORM | 6.6 | 7.4 | `ddl-auto=validate` and JPA mappings work as before |
| Jackson | 2 (`com.fasterxml`) | 3 (`tools.jackson`) | All JSON through Jackson 3; see below |
| Flyway | 11 | 12 | Auto-configuration now comes from `spring-boot-starter-flyway` |
| Testcontainers | 1.21 | 2.0 | Artifacts renamed to `testcontainers-*`; `org.testcontainers.postgresql.PostgreSQLContainer` |
| JUnit | 5 | 6 | Same Jupiter API |
| springdoc-openapi | 2.8 | 3.3 | The 3.x line is the one built for Boot 4 |

Boot 4 splits auto-configuration into modules with their own starters, so the build uses
`spring-boot-starter-webmvc`, `spring-boot-starter-flyway`, `spring-boot-starter-webmvc-test`
and `spring-boot-starter-security-test`. Some annotations moved package, for example
`@WebMvcTest` and `@AutoConfigureMockMvc` are now in
`org.springframework.boot.webmvc.test.autoconfigure`.

### One JSON library

Spring Boot 4, Flyway 12 and springdoc 3 all use Jackson 3. jjwt 0.13 (the latest release) only
ships a Jackson 2 binding (`jjwt-jackson`), which would put a second copy of Jackson on the
classpath just to read and write token claims. So:

- `jjwt-jackson` is not used, and the Maven Enforcer bans `com.fasterxml.jackson.core:jackson-databind`.
- jjwt stays the JWT library. Its JSON reading and writing will go through a small adapter that
  implements jjwt's `Serializer` and `Deserializer` on the application's Jackson 3 `JsonMapper`.
  The adapter and its tests belong to the token story (KAN-55), where it is first needed.

## Consequences

- No Spring Boot major upgrade is owed at go-live.
- Code examples written for Boot 3 (blog posts, older documentation) may use moved packages or
  old starter names; check the Boot 4 documentation first.
- Libraries added later must support Spring Boot 4 and Jackson 3. A library that needs Jackson 2
  is a reason to look for another one, or to record an exception in a new ADR.
- The blueprint's mention of Spring Boot 3.5 is superseded by this record.
