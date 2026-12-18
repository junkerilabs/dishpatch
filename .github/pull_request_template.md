## Summary

<!-- What changes for a user or an operator, and why. One short paragraph. -->

Jira: KAN-

## How it was tested

<!-- Tests added or changed, and anything checked by hand (requests, logs, screenshots). -->

- [ ] `./mvnw verify` passes locally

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
