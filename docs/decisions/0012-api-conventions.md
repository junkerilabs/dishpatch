# 12. REST API conventions

- **Status:** Accepted (reviewed by our own engineering review on 2026-12-18; no separate UI team
  review)
- **Date:** 2026-12-18
- **Story:** KAN-42

## Context

The legacy API grew one endpoint at a time. It wraps every response in a success envelope, mixes
naming styles, returns unbounded lists, and lets some requests through with no tenant. The new UI
is being written at the same time as this backend, and no other client calls the legacy API
(blueprint D6), so the API can be designed again instead of copied. Endpoint stories need one
set of rules before they start, so the UI can build against a contract that behaves the same
everywhere and contract tests (KAN-31) can check it.

The blueprint's REST API standards set the main lines. This record states them as rules and
fills in what the blueprint leaves open: filtering syntax, conditional requests, idempotency
details, how the tenant and the caller are named, and the deprecation policy.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Keep the legacy shapes | No change for the old UI | The old UI is being replaced; carries the envelope, unbounded lists and tenant fallback |
| Resource-oriented REST with HTTP semantics, problem details and an OpenAPI contract | Standard tooling, typed clients, caches and retries work as HTTP intends | Rules must be applied consistently, which tests and review have to enforce |
| GraphQL | Clients pick fields; one endpoint | New tooling for both teams, harder caching and rate limiting, authorization per field |

## Decision

Use resource-oriented REST over JSON, described by an OpenAPI 3.1 document, with the rules
below. Rules marked with a story are built in that story; the rest apply to every endpoint
from its first version.

### Paths and versions

- Every endpoint is under `/api/v1`. A breaking change gets `/api/v2` for the affected
  resources only; additive changes stay in v1.
- Resource names are plural nouns in kebab-case: `/api/v1/menu-items`. Path parameters are
  camelCase ids: `{menuItemId}`.
- Nesting is one level deep, and only where the child cannot exist without its parent:
  `/api/v1/locations/{locationId}/menu-items`. A child is then read and changed at its own top
  level path: `/api/v1/menu-items/{menuItemId}`.
- Actions that are not plain create, read, update or delete are sub-resources named as nouns:
  `POST /api/v1/orders/{orderId}/refunds`, not `POST /api/v1/orders/{orderId}/refund`.
- Platform operator endpoints live under `/api/v1/platform/`. Webhooks live under
  `/webhooks/{provider}`, outside the versioned API. Neither takes the tenant header.

### Methods and status codes

| Method | Use | Success |
| --- | --- | --- |
| `GET` | Read; safe and cacheable | 200, or 304 for a matching `If-None-Match` |
| `POST` | Create, or start an action | 201 with `Location` for a new resource; 202 when work continues in the background; 200 when an action returns a result |
| `PUT` | Replace a whole resource | 200 with the resource |
| `PATCH` | Partial update with JSON Merge Patch (`application/merge-patch+json`) | 200 with the resource |
| `DELETE` | Remove | 204 |

| Status | Meaning |
| --- | --- |
| 400 | Malformed or invalid request, including validation errors with a field list (KAN-40) |
| 401 | Not signed in, or the token is invalid or expired |
| 403 | Signed in but not allowed |
| 404 | Not found, also for a resource that belongs to another tenant, so its existence is not revealed |
| 409 | Conflicts with the current state, such as a duplicate or an action the state does not allow |
| 412 | `If-Match` does not match the current version |
| 413 | Body over the size limit (KAN-45) |
| 415 | Unsupported content type |
| 422 | Well-formed and valid, but a business rule refused it, or an idempotency key reused with a different body |
| 428 | `If-Match` is required and missing |
| 429 | Rate limited, with `Retry-After` |
| 500 | Unexpected error: generic message and correlation id only (KAN-39) |
| 503 | Temporarily unable to serve, such as no free database connection, with `Retry-After` |

### Payloads

- Request and response bodies are JSON with camelCase property names (KAN-37).
- Successful responses carry the resource or the page itself, with no envelope.
- Unknown request properties are rejected with 400, so typos fail loudly. Responses leave out
  properties whose value is null.
- Ids are UUID strings. Enum values are `UPPER_SNAKE_CASE` strings, and a number is never accepted
  in place of one.
- Money is an object with a decimal string at the currency's scale and an ISO 4217 code:
  `{"amount": "12.50", "currency": "USD"}`. Numbers are never used for money: every decimal value
  is a string in both directions, and a request that sends a JSON number for one is refused.
- Instants are ISO 8601 in UTC with milliseconds: `2026-12-18T14:05:00.000Z`. Local dates and
  times, such as business hours, are ISO local values (`2026-12-18`, `09:30:00`), and the
  resource gives the IANA time zone separately: `"timeZone": "America/New_York"`.

### Errors

Every error is an RFC 9457 problem document with media type `application/problem+json` and the
members `type`, `title`, `status`, `detail`, `instance` and `code`. `code` is a stable
`UPPER_SNAKE_CASE` value that clients may branch on; `title` and `detail` are for people and may
change. `type` is the relative reference `/problems/{code in kebab-case}`. Validation errors add
an `errors` list of `field`, `code` and `message`, where `code` is the Bean Validation constraint
name (`NotBlank`, `Size`, `Phone`) and `field` is the property path (`lines[1].quantity`) or the
parameter name (KAN-40). Every error also carries `requestId`, the
correlation id from `X-Request-Id`. Codes are enums implementing `ErrorCode`, one per module
(KAN-39); a published catalogue of codes waits until the UI needs one.

### Lists, filtering and sorting

- Every list is paged; there is no unbounded list endpoint (KAN-38).
- Paging uses Spring Data's web support rather than our own types. Requests send
  `?page=0&size=50`; responses are Spring Data's `PagedModel`:
  `{"content": [...], "page": {"size": 50, "number": 0, "totalElements": 230, "totalPages": 5}}`.
  Pages start at 0. The default size is 50 and any larger request is capped at 100; an endpoint
  may only lower these.
- Lists that grow without limit (orders, ledger entries, events) are read with Spring Data's
  keyset scrolling (`Window` and `ScrollPosition`). The cursor format the web API exposes for them
  is decided with the first such endpoint (KAN-97).
- Filters are named query parameters that match property names: `?status=OPEN`. Repeating a
  parameter means any of the values: `?status=OPEN&status=READY`. Ranges use `From` and `To`
  suffixes, inclusive at the start and exclusive at the end: `?createdAtFrom=...&createdAtTo=...`.
- Sorting uses `?sort=createdAt,desc`, repeatable, from a per-endpoint allow-list of indexed
  properties; any other property is a 400. Every sort ends with the id so pages are stable.

### Concurrency, caching and retries

- Editable resources return an `ETag` built from their version. `PUT`, `PATCH` and `DELETE` on
  them require `If-Match`: 428 when it is missing, 412 when it is stale.
- Cacheable reads return an `ETag` and answer `If-None-Match` with 304. They send
  `Cache-Control: private, no-cache` unless the endpoint documents something else, so clients
  revalidate instead of showing stale data.
- `POST` endpoints that create orders, payments or refunds require an `Idempotency-Key` header
  holding a client-generated UUID; without it the request is refused with 400
  (`IDEMPOTENCY_KEY_REQUIRED`). The server keeps the key with the tenant, the caller, a hash of
  the request and the response for 24 hours. A repeat with the same body returns the original
  status and body. The same key with a different body is refused with 422. A repeat while the
  first request is still running gets 409 (KAN-96).

### Tenant and caller

- Every request outside `/api/v1/platform/` and `/webhooks/` names its tenant. The UI sends the
  tenant's slug in the `X-Tenant` header. A customer storefront may instead be reached on the
  tenant's registered domain, in which case the host names the tenant.
- A missing tenant is refused with 400 (`TENANT_REQUIRED`), an unknown one with 404
  (`TENANT_NOT_FOUND`), and a suspended one with 403 (`TENANT_SUSPENDED`). There is no fallback
  tenant.
- Signed-in requests send the access token as `Authorization: Bearer <token>`. The tenant in
  the token must match the named tenant, or the request is refused with 403
  (`TENANT_MISMATCH`). The refresh token travels only in an `HttpOnly`, `Secure`, `SameSite`
  cookie scoped to the refresh path.
- Operator endpoints name the tenant they act on in the path:
  `/api/v1/platform/tenants/{tenantId}/...`, and those actions are audited.

### Headers on every response

- `X-Request-Id`: the caller's value when it is a valid id, otherwise a generated one (KAN-43).
- `RateLimit` and `RateLimit-Policy` on rate-limited routes, and `Retry-After` with 429 and
  503 (KAN-65).
- No `Server` or framework version headers (KAN-44).

### Live updates

Server-sent events at `/api/v1/locations/{locationId}/events`. Each event has an id, so a client
that reconnects resumes with `Last-Event-ID`.

### Changes and deprecation

- These changes are additive and stay in the same version: a new endpoint, a new optional
  request property, a new response property, a new value a request enum accepts, and a new enum
  value in a response. Clients must ignore response properties they do not know and treat an
  unknown enum value as "other".
- These changes are breaking and need a new version: removing or renaming a property or
  endpoint, a new required request property, changing a type, format or meaning, and narrowing
  what a request accepts, such as removing a value a request enum accepts.
- A deprecated endpoint or version answers with a `Deprecation` header (RFC 9745) holding the
  date it was deprecated, a `Sunset` header (RFC 8594) holding the date it will be removed, and
  a `Link` with `rel="deprecation"` to the changelog entry. It keeps working for at least 90
  days after the `Deprecation` date and is not removed while a known client still calls it.
- The OpenAPI changelog (KAN-47) lists added, changed, deprecated and removed endpoints for each
  version.

## Consequences

- Endpoint stories follow one set of rules, and the UI team can write one client for errors,
  paging, retries and concurrency.
- Shared pieces are built once in the platform stories named above: JSON settings (KAN-37),
  paging settings and the sort allow-list (KAN-38), the problem details handler (KAN-39),
  validation errors (KAN-40), correlation ids (KAN-43), headers and CORS (KAN-44), size limits
  (KAN-45), and the published contract (KAN-47). Idempotency keys are built in KAN-96, and ETags get a shared helper in the
  first endpoint story that needs one.
- The rules are checked by the OpenAPI contract tests and breaking-change check (KAN-31), by
  each endpoint's tests, and in review against the PR template's API section.
- Removing the envelope and the tenant fallback means old clients cannot call the new API. That
  is intended: the old UIs are being retired with the legacy backend.
- Reversing a rule after endpoints exist is a breaking change, so changes to this record are made
  before the endpoints that depend on them.
