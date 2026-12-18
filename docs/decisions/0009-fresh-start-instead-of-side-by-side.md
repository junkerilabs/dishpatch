# 9. Replace the legacy backend at launch; no side-by-side running

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-170 (launch rehearsal), KAN-171 (launch and rollback runbook); import parked in KAN-204

## Context

The legacy backend has no live locations or customers. Running old and new backends side by side
would need two-way data sync, duplicated webhooks and printer registrations, and a way to decide
which system owns each order, for no benefit while there is no production data.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Side-by-side running with sync | Gradual switch | Two-way sync and double ownership of orders and payments; most complex option |
| Migrate legacy data, then switch | Keeps history | There is no production data to move today |
| Launch the new backend fresh; keep the import stories parked | Simplest and safest now | If a customer starts on the legacy system first, the import must be revived |

## Decision

Launch the new backend as a first release. Webhooks and printers are registered fresh for each
location by a setup script. Rollback is allowed only before writes reopen, by taking the new
backend out of service and restoring the database from backup; after that, problems are fixed
forward. The legacy data import stories stay parked in KAN-204, outside go-live.

## Consequences

- The new schema does not need legacy ids. A `legacy_id` column is added only if the import is
  revived.
- The launch rehearsal in staging (KAN-170) and the runbook (KAN-171) must prove the restore path.
