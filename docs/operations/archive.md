# Archiving old records

Old orders, restaurants' audit events and finished provider events can move out of the tables the
application works on into one table, `archived_records` (KAN-188). **It is off.** Nothing moves and
nothing is removed until the owner picks a period and sets it.

## Turn it on

| Setting | Moves | Shortest period |
|---|---|---|
| `ARCHIVE_ORDERS_AFTER` | orders placed longer ago, with their lines, payments, refunds, disputes, delivery and history | `4y` |
| `ARCHIVE_AUDIT_EVENTS_AFTER` | events of restaurants' audit logs | `1y` |
| `ARCHIVE_INTEGRATION_EVENTS_AFTER` | Stripe events that finished longer ago | `1y` |
| `ARCHIVE_ANONYMIZE_ORDERS` | `true` leaves out who ordered and where it went, **for good** | `false` |

Write a period in years or months, such as `7y` or `18m`. An empty value turns that kind off again;
what is archived stays archived. A shorter period than the table allows stops the application's
start, and the database refuses it too. Take a backup first
([backup-and-restore.md](backup-and-restore.md)).

`record-archive` then runs every night at 04:30 UTC, 500 records at a time and up to 50,000 of each
kind a night, oldest first. It logs `Archived old records` with `kind` and `items`.

These stay where they are, whatever their age:

- an order that is not picked up, delivered or cancelled, or has a refund or dispute still open
- an order of a day whose sales summary (`sales_days`) is missing or out of date, because the sales
  reports count that day from its orders. Summaries are made for the last two years, so orders that
  were already older when the summaries started stay too
- a provider event that is not finished
- the operators' own log (`platform_audit_events`), the loyalty points ledger and coupon uses

Links that let a guest open the order and printed tickets are deleted with the order and not
archived: the links are secrets and the tickets repeat the order.

## What people see

An archived order is gone from order lists, customers' histories, exports, the operators' fee
reports and the count of returning guests; an archived audit event is gone from the activity log.
Loyalty balances and coupon limits don't change, and sales reports go on from the daily summaries. So
pick a period longer than any list or fee report anyone still needs.

Two rare things make a sales report count an archived day from the orders that are left: a change to
an order of that day, for example a refund of a restored one, and a location that moves to another
time zone. Restore that day's orders first, or use the report from before.

## Periods to choose from

Suggestions, not legal advice; the rules were read on December 26, 2026.

| Records | Suggested | Why |
|---|---|---|
| Orders | `7y` | The IRS asks for 3 years as a rule, 6 when over a quarter of income was left out and 7 for bad debts [1]. California asks for 4 years, point-of-sale data included [2]. New York asks for 3 years after the tax return is due, and for every single sale, not totals [3]. Toast shows 48 months of reports [4]. |
| Audit events | `2y` | PCI DSS 10.5.1 asks for 12 months, the last 3 at hand. |
| Provider events | `1y` | Their payload is already emptied after 90 days, and Stripe resends an event for a few days at most. |

1. https://www.irs.gov/businesses/small-businesses-self-employed/how-long-should-i-keep-records
2. https://cdtfa.ca.gov/formspubs/pub116/retaining-records.htm
3. https://www.tax.ny.gov/pubs_and_bulls/tg_bulletins/st/record-keeping_requirements_for_sales_tax_vendors.htm
4. https://support.toasttab.com/en/article/Can-I-download-a-back-up-of-all-of-my-Toast-data

## Find and restore a record

Any operator lists a restaurant's archived records with
`GET /api/v1/platform/tenants/{tenantId}/archived-records`, by `kind`, `reference` (the order
number, or the event's action or type) and time, a page at a time. An administrator puts one back
with `POST .../archived-records/{recordId}/restoration`. It is then in every list and report again
for 30 days (`dishpatch.archive.restored-for`); restoring it again starts the 30 days anew, and the
next run after that archives it again. The restoration is in the activity log as
`ARCHIVED_RECORD_RESTORED`.

`ARCHIVED_RECORD_NOT_RESTORABLE` (409) means something the record names was deleted since, such as
its customer's account. The record itself is whole: read `document` in `archived_records`.

To put everything back, for example after a wrong period, turn the periods off and run as the schema
owner. Orders whose people were removed come back without them:

```sql
SELECT kind, reference, restore_archived_record(tenant_id, id, now() + interval '100 years')
  FROM archived_records
 WHERE restored_until IS NULL;
```

## A customer who deletes their account

Deleting an account takes the person out of their archived orders too, for good, and the copy of
their data they can download lists those orders (KAN-69).

## For developers

- PostgreSQL only: the archive is four functions and one table in the `archive_old_records`
  migration. The application's login may not delete orders, payments or audit events; it may call
  these functions, which delete a row only together with archiving it.
- A new table that points at an order makes the archive refuse that order, and
  `RecordArchiveIT` fails until the migration that adds the table also decides what happens to its
  rows. What a kitchen marked on its tickets is not kept: those rows are deleted with the order.
- Finding a customer's archived orders reads all of that restaurant's archived orders, which is fine
  while there are few and someone asks rarely. Once a restaurant has some hundred thousand of them,
  keep the customer's id and email in columns of their own with an index.
- A migration that renames or drops a column of an archived table does the same in
  `archived_records.document`. A new required column needs a default.
