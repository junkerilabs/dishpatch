# 11. Database conventions: a clean schema with the rules enforced by PostgreSQL

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-35

## Context

The legacy schema carries five migrations that repair drift after the fact, 49 columns typed as
PostgreSQL `ENUM`, two location columns stored as floating point, and delete rules that cascade
into financial records ([legacy review](../legacy-review.md)). The new backend starts a clean
schema designed for its own domain model; the legacy schema is an input to a possible import
(parked in KAN-204), not a constraint.

Every module will add tables in its own stories. Without written rules, each one would choose its
own keys, names, delete rules and tenant handling, and the schema would drift again. The rules
below apply to every migration, and a test checks the ones that can be checked mechanically.

## Decision

### Engine and access

- PostgreSQL 18 with PostGIS (blueprint D2, D3; moved from 17 on Dec 19, 2026, to match the
  Aiven integration database), one database per environment.
- JPA with Hibernate for aggregates loaded and changed as a whole; `JdbcClient` with plain SQL for
  reports, exports, outbox claims and bulk updates.
- Hibernate never changes the schema: `ddl-auto=validate` in every environment, so an entity that
  does not match a migration fails at startup.

### Migrations

- Flyway SQL files in `src/main/resources/db/migration`, named `V<number>__<description>.sql`,
  where the description says what the migration does (`V2__create_tenants_and_outbox`).
- Forward-only. No down migrations, and a migration that has been applied anywhere is never
  edited; a mistake is fixed by a new migration.
- Small: one concern per migration, normally the tables of one story. Each is reviewed like code,
  including by the review bot.
- Changes that the running version would break on use expand and contract: add, write both,
  backfill, switch reads, then drop in a later release.
- Long index builds on large tables use `CREATE INDEX CONCURRENTLY` in a migration of their own,
  because that statement cannot run inside a transaction.
- In deployed environments migrations run as their own step before the new version starts, not
  from every instance at boot (blueprint section 5); that step is built with the deployment
  stories. Locally and in tests Flyway runs at startup.

### Naming

- Tables are plural `snake_case` (`orders`, `order_items`); columns are `snake_case`.
- Constraints and indexes carry a type prefix and the table name: `pk_<table>`,
  `fk_<table>_<column>`, `uq_<table>_<columns>`, `ck_<table>_<column>`, `ix_<table>_<columns>`,
  and `ex_` for exclusion constraints. Triggers are `trg_<table>_<purpose>`.

### Keys and tenancy

- Every table has a single-column primary key `id` of type `uuid`, holding a UUIDv7 (blueprint
  D9). The application generates the value (Hibernate's version 7 UUID generator, or the shared
  id generator for plain SQL), because PostgreSQL 17 has no built-in UUIDv7 function. Time-ordered
  ids keep B-tree inserts local, unlike random UUIDv4.
- Every tenant-owned table has a non-null `tenant_id` with a foreign key to `tenants` and an index
  whose first column is `tenant_id`.
- A tenant-owned parent declares `uq_<table>_tenant_id_id UNIQUE (tenant_id, id)`, and its
  children reference it with a composite foreign key `(tenant_id, <parent>_id)`, so a row can
  never point at another tenant's row. Hibernate's `@TenantId` filtering (KAN-51) is the first line
  of defence; these keys are the second.
- `tenants` itself is not tenant-owned. Any other table without `tenant_id` has to be added to the
  global table list in `SchemaConventionsIT`, so leaving the column out is a reviewed decision. Natural keys are unique constraints, scoped to the tenant
  where they belong to one (one coupon code per tenant).

### Types and constraints

- The database enforces what it can: `NOT NULL`, `CHECK`, unique constraints and foreign keys.
- States and other fixed value sets are `text` with a `CHECK (column IN (...))`, never a
  PostgreSQL `ENUM`, so a value can be added or retired with a plain migration.
- Money is `numeric(12,2)` unless a column states another scale, with a `CHECK` on its sign where
  the business has one. Never `real`, `double precision` or `money`.
- Rates and percentages are `numeric` with an explicit precision and scale, such as
  `numeric(7,4)` for a tax rate. Unbounded `numeric` is not used.
- Times are `timestamptz`, stored and compared in UTC. Business times (an order's placed time, a
  coupon's expiry) are written by the application from its injected `Clock`.
- Locations and delivery areas are PostGIS `geography`, never latitude and longitude as floating
  point.
- Structured payloads use `jsonb` with a `CHECK` on their shape where one is fixed, never `json`.
- Every table has `created_at` and `updated_at` as `timestamptz NOT NULL DEFAULT now()`. They are
  audit columns kept by the database: the shared `set_updated_at()` trigger refreshes `updated_at`
  on every update, so JPA and plain SQL updates behave the same. Entities map them read-only.
- Aggregates that can be edited concurrently have a `version bigint NOT NULL DEFAULT 0` column
  for optimistic locking.

### Delete rules

- Every foreign key states its delete rule: `ON DELETE RESTRICT`, or `ON DELETE CASCADE` for true
  child rows that have no meaning without their parent (an order's line items). `SET NULL`,
  `SET DEFAULT` and the implicit `NO ACTION` are not used.
- Financial records (orders, payments, refunds, loyalty ledger entries) are never cascaded into:
  anything that references them, or that they reference, uses `RESTRICT`. So do the records of what
  happened at a location or to an order (reviews, print jobs, provider events, plan history): a
  location with a history is archived, never deleted (V573, KAN-292).
- Soft delete (a `deleted_at timestamptz` column) only where the business needs history, such as
  menu items and coupons; everything else is deleted for real.

### Indexes

- Every foreign key has an index whose leading columns are the key's columns.
- Columns that filter or sort a large query get an index, partial where the query always filters
  on a state (`WHERE status = 'pending'`).

## Consequences

- `SchemaConventionsIT` checks every table the migrations create, so a migration that breaks one of
  these rules fails `./mvnw verify`: UUID primary key named `pk_<table>`, audit columns and their
  trigger, no `ENUM` types, no floating point, unzoned timestamps, `json` or unbounded `numeric`,
  prefixed constraint and index names, indexed foreign keys with an explicit delete rule, and the
  tenant column rules. The audit check also wants `DEFAULT now()` and an enabled `BEFORE UPDATE FOR
  EACH ROW` trigger with no column list or condition, and an index only counts for a foreign key or
  `tenant_id` when it is valid and not partial. Rules a query cannot judge (money scale, composite keys between parent and
  child, expand and contract) are review items.
- Migration behaviour is tested against PostgreSQL in Testcontainers, never an in-memory database.
- `V1` (PostGIS) was already applied in local and CI databases before this decision, so the shared
  tables start at `V2` rather than being folded into `V1`.
- Adding a value to a state list is a one-line migration that replaces the `CHECK`. Renaming a
  table or column needs expand and contract.
- Reversing a convention later means a migration per affected table, so changes to this record
  need their own ADR.
