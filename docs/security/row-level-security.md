# Row-level security

Tenant isolation has two guards. The application's own is the first: Hibernate's `@TenantId` on every
tenant-owned entity, and `TenantJdbc` for plain SQL. The database is the second (KAN-181): a policy
on every tenant-owned table hides other tenants' rows from a statement that forgot to ask for one
tenant, and refuses to write a row for another.

## How it works

- `TenantDataSource` writes the tenant bound in `TenantContext`, or nothing, to the connection's
  `dishpatch.tenant_id` setting each time the pool hands a connection out, on the primary and on the
  read replica. A pooled connection therefore never carries one tenant into the next use.
- `V591` gives every table with a required `tenant_id` the policy `tenant_isolation`, and makes the
  published views read with the caller's rights, so they are held to it too.
- A migration that creates a tenant-owned table ends with `CALL isolate_tenant_rows('the_table');`.
  `SchemaConventionsIT` fails when one does not.

## What it does not do

With the setting empty or missing, every row is visible. Nightly jobs, operator pages and signing in
by host name work across tenants, and the previous release, which a failed deploy goes back to, never
sets it: a stricter rule would lock both out. So the policies catch a forgotten tenant condition while
a tenant is bound. They don't stop someone who can already run any SQL as the application's login,
and they are no reason to drop the tenant condition from a query.

## Roles

| Login | Held by the policies | Used for |
|---|---|---|
| `DATABASE_USERNAME` (`dishpatch_app`) | Yes | The application |
| `POSTGRES_USER`, the schema owner | No, as the tables' owner | Migrations, backups, `psql` on the server |

`deploy/postgres/create-runtime-login.sh` already creates the application's login as `NOSUPERUSER
NOBYPASSRLS`, and V24 stops a deploy whose application and migrations share a login, so this needs
no change on a server. To check one:

```sql
SELECT rolname, rolsuper, rolbypassrls FROM pg_roles WHERE rolname = 'dishpatch_app';
```

Both must be `f`; with either `t` the policies are skipped without an error.

A foreign key, a cascade and a `SECURITY DEFINER` function run with the owner's rights, so the
policies do not hold them.

## What it costs

Measured on PostgreSQL 18 with 500,000 orders of 50 restaurants over three years, averages in
milliseconds with prepared statements:

| Query | Without | With |
|---|---|---|
| Newest 51 orders of a location | 0.16 | 0.17 |
| One order by its number | 0.05 | 0.06 |
| One month's sales of a location | 0.11 | 0.12 |
| One order by id | 0.05 | 0.06 |

Naming the tenant is one more round trip per connection, about 0.05 ms beside the database and a full
round trip to a database further away.

The wording of the policy keeps it that cheap. PostgreSQL guesses how many rows a condition lets
through, and only `IS NOT NULL` around the whole of it makes that guess nearly all, so a query gets the
plan it had without the policy. With a plain `CASE` it guesses half, again for every joined table, and
the first query took 22 ms, because all of a location's orders were sorted for one page.

PostgreSQL applies a policy before any condition whose function might leak a value in an error, such
as text search and `lower()`. Those conditions filter the tenant's rows after they are read instead of
using their own index, which is fine for a menu or a coupon list. Check the plan, as the
application's login, before using one on a table that grows large in one tenant.

## Switching it off

If a policy ever stands in the way in production, the schema owner can open one table at once,
without a deploy, while the cause is fixed:

```sql
ALTER TABLE orders DISABLE ROW LEVEL SECURITY;
```
