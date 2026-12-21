# Permission set per role

Who may call each staff and customer endpoint. Roles form a ladder: an owner holds every right of
a manager, and a manager every right of staff (Spring Security `RoleHierarchy` in
`AuthorizationConfiguration`). Customers are a separate audience with their own token.

Each rule is enforced twice: a URL rule in `SecurityConfiguration` (so a caller without the role
gets 403 before the request body is validated) and `@PreAuthorize` on the handler.
`AuthorizationMatrixIT` calls every endpoint as every kind of caller and fails the build when an
endpoint is missing from its list or answers differently from this page.

When a card adds an endpoint, it adds a row here and an entry to `AuthorizationMatrixIT`.

## Public (no sign-in)

| Endpoint | Rule |
| --- | --- |
| `GET /api/v1/locations`, `GET /api/v1/locations/{id}` | anyone |
| `GET /api/v1/locations/{id}/announcements` | anyone |
| `POST /api/v1/locations/{id}/delivery-check` | anyone, rate limited |
| Sign-up, sign-in, refresh, logout, password forgot and reset, email confirm | anyone |

## Customers

| Endpoint | Rule |
| --- | --- |
| `/api/v1/me/addresses/**` | customer, own addresses only |

## Staff administration

| Endpoint | Staff | Manager | Owner |
| --- | --- | --- | --- |
| `GET /api/v1/admin/locations`, `GET`/`PUT /api/v1/admin/locations/{id}` | no | yes | yes |
| `POST /api/v1/admin/locations` (open a location) | no | no | yes |
| `DELETE /api/v1/admin/locations/{id}` (archive) | no | no | yes |
| Location hours, special hours, closure, geocode, maps config | no | yes | yes |
| Location delivery zones and announcements | no | yes | yes |
| `GET /api/v1/admin/users`, `GET /api/v1/admin/users/{id}` | no | yes | yes |
| `POST /api/v1/admin/users/invitations` | no | yes, as staff or manager | yes, any staff role |
| `PUT /api/v1/admin/users/{id}/role` | no | yes, up to manager | yes, any staff role |
| `PUT /api/v1/admin/users/{id}/status` | no | yes, not on owners | yes |
| `GET /api/v1/audit-events` | no | no | yes |

Managers act on every location until per-location assignments come back with KAN-77.

## Rules on users (KAN-70)

- Nobody gives a role above their own: a manager invites or promotes up to manager; only an owner
  makes another owner.
- Nobody changes a user who ranks above them, so a manager cannot demote or disable an owner.
- Nobody changes their own role or status through these endpoints.
- The restaurant always keeps at least one active owner: demoting or disabling the last one is
  refused with `LAST_OWNER`.
- The caller's role is read from the database at the time of the request, not from the access
  token, so a demotion counts at once.
- A role change or a disable ends every session of that user and is written to the audit log
  (`ROLE_GRANTED`, `ROLE_REVOKED`, `USER_DISABLED`, `USER_ENABLED`, `USER_INVITED`).
