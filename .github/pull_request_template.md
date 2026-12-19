## Summary

<!-- What changes for a user or an operator, and why. One short paragraph. -->

Jira: KAN-

## How it was tested

<!-- Tests added or changed, and anything checked by hand (requests, logs, screenshots). -->

- [ ] `./mvnw verify` passes locally
- [ ] JUnit tests cover the new or changed logic
- [ ] An API end-to-end test (`*E2eIT`) covers each added or changed endpoint, or this card changes no behaviour or API (documentation or planning only)

## Simplicity First

See [CONTRIBUTING](https://github.com/manishshres/dishpatch/blob/main/CONTRIBUTING.md#engineering-rules--simplicity-first).

- [ ] Nothing here is speculative; every part is needed for the Jira story (YAGNI)
- [ ] Reuses existing code, Java standard library or Spring Boot features before adding anything new
- [ ] Custom code is only where no mature library or framework feature fits, and the reason is stated above
- [ ] New or changed dependencies: none, or the current stable release was checked on Maven Central or the project's release page (version and where it was checked stated above); the Spring Boot BOM version is used when it manages the library
- [ ] No duplicated business logic; all affected callers were checked
- [ ] Validation, error handling and security safeguards are kept; non-trivial logic is tested
- [ ] Known shortcuts are documented with when to replace them

## Database migrations

- [ ] No migration in this change
- [ ] New Flyway migration is forward-only and does not edit an applied script
- [ ] Safe to run while the previous release is serving traffic (no destructive change in the same release)
- [ ] Large tables: indexes created concurrently, backfills run in batches

## Security impact

- [ ] No change to authentication, authorization, tenancy, payments or personal data
- [ ] New endpoints are denied by default and allow only the roles they need
- [ ] Input is validated, and errors do not leak internals
- [ ] No secrets, tokens or card data in code, logs, tests or fixtures

## API changes

- [ ] No change to the public API
- [ ] OpenAPI description updated for added or changed endpoints
- [ ] Change is additive, or the breaking change is agreed and versioned
