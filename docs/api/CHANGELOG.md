# API changelog

Changes to the API contract in `openapi.json`, newest first. Each version lists added, changed
and removed endpoints and schemas. The Unreleased section becomes a version at the end of each
phase and is shared with the UI team.

## Unreleased

### Added

- The contract itself: OpenAPI 3.1, served at `/v3/api-docs` in local development and staging
  and committed as `docs/api/openapi.json`.
- `bearerAuth` security scheme. Every operation needs a bearer token unless it is marked public.
- `Problem` schema for every error response, with the full list of error codes in `code` and in
  the `x-error-codes` extension, and the `errors` list of validation problems.
- Shared problem responses with examples: `BadRequest`, `Forbidden`, `NotFound`,
  `ContentTooLarge`, `UnsupportedMediaType` and `UnexpectedError`.
- `X-Request-Id` header on every response, marked required.

### Changed

- Nothing yet.

### Removed

- Nothing yet.

No endpoints exist yet; they arrive with the feature phases.
