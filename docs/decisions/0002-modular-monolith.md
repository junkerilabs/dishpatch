# 2. Modular monolith: modules, boundaries and allowed dependencies

- **Status:** Accepted
- **Date:** 2026-12-18
- **Story:** KAN-17

## Context

The blueprint (section 3) chooses a modular monolith: one Maven project, one image, one
PostgreSQL database, with each business area as a top-level package that other areas may use
only through a public API or domain events. Without a written, tested rule set, those
boundaries erode one convenient import at a time, and the option of extracting a module later
disappears. This record fixes the conventions and the dependency direction so that ArchUnit can
check them on every build.

## Decision

### Base package and modules

All production code lives under `dev.manish.dishpatch`. Every package directly below it is one
of these modules, and nothing else:

| Module | Owns |
| --- | --- |
| `platform` | operator accounts, tenants, plans and billing state, Dishpatch fee tiers and processing rates, restaurants' design requests |
| `identity` | users, roles, sign-in, tokens, password reset |
| `location` | locations, business hours, holidays, delivery radius, settings, fee payer, accounts with the providers a location connects itself |
| `menu` | categories, items, modifiers, availability, images |
| `cart` | cart validation and pricing preview |
| `pricing` | the single pricing component: subtotal, tax, tips, fees, discounts |
| `order` | orders, items, states, kitchen workflow, dashboards, exports |
| `coupon` | coupons, limits and reservations; discounts that come off by themselves |
| `payment` | Stripe payments, webhooks, refunds |
| `loyalty` | points, tiers, earn and redeem |
| `printing` | ESC/POS rendering, printers, MQTT delivery |
| `delivery` | DoorDash Drive quotes, dispatch and status |
| `review` | review sync and replies |
| `reservation` | bookings by party size, reservation hours, guest limit and blocked times |
| `inquiry` | requests to cater an event, which staff follow up, and messages from the contact page |
| `timeclock` | when staff clock in and out on a till, their breaks, time sheets and their corrections |
| `notification` | email, messages to phones and live events (SSE) |
| `marketing` | the emails a restaurant sends by itself: who gets one, its offer and what it brought in |
| `shared` | money, time, errors, tenancy, outbox, security, observability building blocks |

The application class `DishpatchApplication` is the only type in the base package itself.

### Public API and internals

- A module's **root package** (for example `dev.manish.dishpatch.menu`) is its public API: the
  interfaces, records and domain events other modules may use.
- Its sub-packages are internal. No other module may refer to them.
- Types in the root package must not expose internal types in their signatures, fields or
  supertypes, otherwise the internals leak through the public API.
- `shared` is the exception: every package in it is usable by all modules, and it depends on no
  module.

### Published views

When another module has to search or sort by a module's data inside one query, the owning
module may publish a read-only database view as part of its public API, instead of a lookup in
Java. The owner creates the view in its own migration, names it after itself, keeps only the
columns other modules need (never secrets or sign-in data) and revokes writes from the
application's login. Other modules read the view and never the owner's tables, and every query
on it is scoped by tenant like any other.

| View | Owner | Columns | Read by |
| --- | --- | --- | --- |
| `identity_user_directory` (V423) | `identity` | `user_id`, `tenant_id`, `name`, `email`, `active` | `loyalty`, `order`, `platform` |
| `identity_operator_directory` (V567) | `identity` | `operator_id`, `name` | `platform` |
| `identity_audit_log` (V567) | `identity` | every audit event of every tenant and of the platform, without the user agent | `platform` |
| `location_directory` (V571) | `location` | `location_id`, `tenant_id`, `name`, `opened_at`, `plan_id`; open locations only | `platform`, `marketing` |
| `payment_payout_directory` (V571) | `payment` | `location_id`, `tenant_id`, `payouts_on`, `since` | `platform`, `location` |
| `order_counted_orders` (V571, V574) | `order` | `tenant_id`, `location_id`, `placed_at`, `currency`, `payment_method`, `total`, `dishpatch_fee`, `no_dishpatch_fee_reason` of the orders that reports count | `platform`, `location` |
| `location_names` (V574) | `location` | `location_id`, `tenant_id`, `name`, `time_zone`; archived locations too | `platform` |
| `payment_processing_fees` (V574) | `payment` | `tenant_id`, `location_id`, `paid_at`, `currency`, `estimated_fee`, `actual_fee`, `difference` of each payment that went through | `platform` |
| `loyalty_member_directory` (V570) | `loyalty` | `user_id`, `tenant_id` | `order` |
| `loyalty_order_discounts` (V581) | `loyalty` | `order_id`, `tenant_id`, `loyalty_discount` | `order` |
| `loyalty_birthdays` (V750) | `loyalty` | `tenant_id`, `user_id`, `email`, `birth_month`, `birth_day`, `birthday_set_at` of active accounts | `marketing` |
| `order_guest_orders` (V750) | `order` | `tenant_id`, `order_id`, `location_id`, `email`, `placed_at`, `currency`, `kept` (the total without refunds), `coupon_id` of the orders that reports count and that have an address | `marketing` |
| `notification_offer_readers` (V751) | `notification` | `tenant_id`, `email`, `agreed_at` of who wants offers now | `marketing` |

The console's lists for platform operators span every restaurant, so `platform` reads these views
without a tenant, through `TenantJdbc.acrossTenants`.

Archiving is the one place where a module moves rows it doesn't own (KAN-188): `platform` calls the
functions of the `archive_old_records` migration, which take old orders and events out of their
owners' tables with everything that belongs to them, in one transaction inside the database.

`TableOwnershipTest` fails the build when code outside `identity` names the `users` table in SQL.

### Layers inside a module

| Package | Contains | May be used by |
| --- | --- | --- |
| `api` | REST controllers, request and response records | nobody (entry point only) |
| `application` | use-case services; the only place for `@Transactional` | `api` |
| `domain` | entities, value objects, rules | `api`, `application`, `infrastructure` |
| `infrastructure` | Spring Data repositories, JdbcClient queries, external clients | `application` |

Every layer is optional; a small module may have only a root package and `application`.
Controllers (`@RestController`, `@Controller`) live only in `api`; Spring Data repositories live
only in `infrastructure`.

### Allowed dependencies between modules

A module may always use itself and `shared`. Beyond that, only these arrows are allowed, and
the graph must stay free of cycles:

| Module | May use the public API of |
| --- | --- |
| `shared` | (nothing) |
| `identity` | (nothing) |
| `platform` | `identity`, `pricing` |
| `location` | `identity`, `platform`, `pricing` |
| `menu` | `location` |
| `pricing` | (nothing; a pure calculator fed by its callers) |
| `coupon` | `location`, `pricing` |
| `loyalty` | `identity`, `location` |
| `cart` | `menu`, `location`, `pricing`, `coupon`, `loyalty` |
| `order` | `identity`, `location`, `menu`, `cart`, `pricing`, `coupon`, `loyalty`, `timeclock` |
| `payment` | `identity`, `order`, `location`, `pricing`, `coupon`, `loyalty` |
| `delivery` | `order`, `location` |
| `printing` | `order`, `payment`, `location`, `menu` |
| `review` | `location` |
| `reservation` | `location` |
| `inquiry` | `location` |
| `timeclock` | `identity`, `location` |
| `notification` | `identity`, `platform`, `location`, `order`, `payment`, `delivery`, `reservation`, `printing`, `inquiry` |
| `marketing` | `identity`, `platform`, `location`, `menu`, `coupon`, `notification` |

Three consequences follow from the direction of these arrows:

- A module that reacts to another module's domain event depends on the publisher (it imports
  the event record from the publisher's root package). Publishers never know their listeners.
  For example, `printing` handles `order` events; `order` knows nothing about printers.
- Where a lower module would otherwise need to call back up, the higher module calls the lower
  one instead. `loyalty` does not listen to orders or payments; `order` and `payment` call
  `loyalty`'s public API to earn, redeem and reverse points, which keeps the graph acyclic.
- Exporting and deleting a customer's data starts in `identity` and reaches every module, with no
  new arrow: each module that keeps personal data has a `shared/privacy/CustomerRecords` bean, and
  `identity` calls whatever beans there are (KAN-69). A new table with customer data needs one.

### Enforcement

`src/test/java/dev/manish/dishpatch/architecture` holds the rules:

- `Modules` is the executable copy of the dependency table above.
- `ArchitectureRules` defines one ArchUnit rule per convention in this record, plus general
  coding rules (no field injection, no `java.util.logging`, no `System.out`/`System.err`, no
  generic exceptions).
- `ModuleArchitectureTest` applies every rule to the production classes on every build.
- `ArchitectureRulesTest` proves each rule accepts a legal layout and rejects its violation,
  using small sample packages under `dev.manish.architecturefixtures` (kept outside the base
  package so component scanning in other tests never sees them).

## Consequences

- A boundary violation fails `mvn verify` locally and in CI, with a message naming the class
  and the rule.
- Adding a module, or a new arrow between modules, needs a change to this record and to
  `Modules` in the same pull request. A reviewer sees the architectural change explicitly.
- The rules allow empty modules, so they hold from the first commit and tighten automatically
  as each phase adds code.
- Cross-module side effects still go through the outbox (blueprint section 3); these rules
  check only who may refer to whom, not how side effects are delivered.
