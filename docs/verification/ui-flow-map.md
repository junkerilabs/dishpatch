# UI flow map

The new UI is rewritten alongside this backend, so it is a planned dependency of every phase. This
page lists each UI flow, the calls it makes, and the backend story that delivers each call. It
covers the five flows the new UI needs: storefront, customer account, brand admin, kitchen and
printer status, and platform console.

The calls are taken from the legacy backend's routes at legacy commit
`4a4a7a74db85da8fa7b82e856b8327274ad956bb`, since that is what the current UIs call. The new API
does not keep those paths ([ADR 0010](../decisions/0010-verification-strategy.md), "Not compared
with legacy"): each story designs its own endpoint under the
[API conventions](../decisions/0012-api-conventions.md), and the
[OpenAPI document](../api/openapi.json) is the contract the UI builds against.

## How this map is kept

- **Owner.** Manish owns every flow, both the UI and the backend stories behind it, until the
  project has more people. The owner decides each gap below.
- **Phase review.** At the start of each phase, check the rows for that phase: every call has a
  story in the phase, and every gap is either a backlog story or marked dropped. A gap becomes a
  backlog story before its phase starts.
- **Endpoint changes.** When a story merges, replace the legacy call in its rows with the new
  method and path from `docs/api/openapi.json`, and mark the row built. When an endpoint changes
  later, update its rows in the same pull request.
- **Phase close.** A phase closes only after its UI flows have run against staging (KAN-201 runs
  the end-to-end tests for go-live).

Phases follow the epics: 2 security and tenancy (KAN-7), 3 users and locations (KAN-8), 4 menu
(KAN-9), 5 orders and coupons (KAN-10), 6 payments and refunds (KAN-11), 7 loyalty (KAN-12,
deferred until after go-live), 8 kitchen printing (KAN-13), 9 integrations (KAN-14), 10 platform
console (KAN-15). "Deferred" means the story is in KAN-206 or KAN-12 and comes after go-live;
"dropped" means the re-plan removed it (KAN-207) and the UI does without it.

A flow is complete in its target phase except for steps that name a later phase or are deferred.
Those steps are checked against staging in their own phase, so the storefront closes in phase 6
without its Reviews step, which closes with KAN-148 in phase 9.

## Flows

| Flow | Owner | Target phase (flow complete) | Who uses it |
| --- | --- | --- | --- |
| Storefront | Manish | 6 | Customers and guests ordering from a brand's site |
| Customer account | Manish | 5 | Signed-in customers |
| Brand admin | Manish | 9 | Brand owners, admins and managers |
| Kitchen and printer status | Manish | 8 | Staff at a location |
| Platform console | Manish | 10 | Platform operators |

### Storefront

| Step | Legacy call | Story | Phase |
| --- | --- | --- | --- |
| Resolve the brand from the site's domain | every request | KAN-50 | 2 |
| Load branding, features and public keys (payments, maps, Turnstile) | `GET /v1/locations/:id/payment-config`, `turnstile-config`, `maps-config` | KAN-80, KAN-147 | 3 |
| List and find locations | `GET /v1/locations`, `GET /v1/locations/nearby` | KAN-74 | 3 |
| Location detail, hours and open now | `GET /v1/locations/:id`, `/hours`, `/status` | KAN-74, KAN-75, KAN-81 | 3 |
| Announcements | `GET /v1/locations/:locationId/announcements` | KAN-78 | 3 |
| Reviews | `GET /v1/reviews` | KAN-148 | 9 |
| Menu, categories, item and modifiers, search | `GET /v1/menu/:locationId`, `/categories`, `/categories/:id`, `/search`, `GET /v1/menu/items/:id`, `/modifiers` | KAN-86 | 4 |
| Check the delivery address and get a delivery quote | `POST /v1/locations/:id/validate-address`, `/delivery-quote` | KAN-79, KAN-147 | 3 |
| Bot check on checkout and sign-in forms | Turnstile token on the form | KAN-59 | 2 |
| Apply a coupon | `POST /v1/coupons/validate` | KAN-100 | 5 |
| Validate the cart and place the order, signed in or as a guest | `POST /v1/orders` | KAN-95, KAN-93, KAN-96, KAN-193, KAN-208 | 5 |
| Pay | `POST /v1/stripe/create-payment-intent` | KAN-111, KAN-112 | 6 |
| Confirmation and guest order lookup | `GET /v1/orders/:id` | KAN-97, KAN-208 | 5 |
| Loyalty points on the cart | `GET /v1/loyalty/program`, `POST /v1/loyalty/quote` | KAN-122 | 7, deferred |

### Customer account

| Step | Legacy call | Story | Phase |
| --- | --- | --- | --- |
| Sign up and sign in | `POST /v1/auth/register`, `/login` | KAN-58 | 2 |
| Stay signed in, sign out, sign out everywhere | `POST /v1/auth/refresh-token`, `/logout`, `/logout-all` | KAN-60 | 2 |
| Current user | `GET /v1/auth/me` | KAN-63 | 2 |
| Forgot, reset and change password | `POST /v1/auth/forgot-password`, `/reset-password`, `PUT /v1/auth/change-password` | KAN-62 | 2 |
| Profile: view, edit, deactivate | `GET`, `PUT`, `DELETE /v1/users/profile` | KAN-63 | 2 |
| Avatar upload | `POST /v1/upload` | KAN-82 | 3 |
| Saved addresses | `GET`, `POST /v1/addresses`, `PUT`, `DELETE /v1/addresses/:id`, `PATCH /v1/addresses/:id/default` | KAN-72 | 3 |
| Order history and detail | `GET /v1/orders`, `GET /v1/orders/:id` | KAN-97 | 5 |
| Cancel an order | `PUT /v1/orders/:id/cancel` | KAN-98 | 5 |
| Live order status | `GET /v1/orders/events` | KAN-107 | deferred; the page refreshes the order detail instead |
| My coupons and coupon history | `GET /v1/coupons/my-coupons`, `/usage-history` | KAN-102 | dropped |
| Saved payment methods | (inside payment intent) | KAN-113 | deferred |
| Account settings and data export | none in legacy | KAN-69 | deferred |
| Loyalty balance, history and rewards | `GET /v1/loyalty/me`, `/me/transactions`, `/me/rewards` | KAN-125 | 7, deferred |

### Brand admin

| Step | Legacy call | Story | Phase |
| --- | --- | --- | --- |
| Staff sign in | `POST /v1/auth/login` | KAN-58 | 2 |
| Users: list, search, detail, edit, deactivate, invite staff | `GET /v1/users`, `/search`, `/:id`, `PUT /v1/users/:id`, `PATCH /v1/users/:id/status` | KAN-70 | 3 |
| A customer's addresses | `GET /v1/users/:id/addresses` | none | gap |
| Bulk status change and user export | `PUT /v1/admin/users/bulk-status`, `GET /v1/admin/users/export` | KAN-71 | dropped |
| Dashboard and user analytics | `GET /v1/admin/dashboard/stats`, `/analytics/users` | KAN-71 | dropped |
| System health | built: `GET /actuator/health` (also `/livez`, `/readyz`); legacy `GET /v1/admin/system/health` | KAN-41 (Actuator) | built |
| Plan status | `GET /v1/admin/plan-status` | KAN-162 | 3 |
| Locations: list, create, edit, archive, open or closed | `GET /v1/locations/management/all`, `POST /v1/locations`, `PUT`, `DELETE /v1/locations/:id`, `PATCH /v1/locations/:id/status` | KAN-76 | 3 |
| Location settings: hours, payment methods, accepting orders, delivery provider | `PUT /v1/locations/:id/hours`, `PATCH /v1/locations/:id/payment-methods`, `/accepting-orders`, `/delivery-provider` | KAN-75, KAN-76 | 3 |
| Closed for today | `PATCH /v1/locations/:id/closed-for-today` | KAN-81 | 3 |
| Geocode a location's address | `POST /v1/locations/:id/geocode` | KAN-147 | 3 |
| Location managers | `GET`, `POST /v1/locations/:locationId/managers`, `DELETE /v1/locations/:locationId/managers/:managerId` | KAN-77 | deferred |
| Announcements | `POST /v1/locations/:locationId/announcements`, `PUT`, `DELETE /v1/announcements/:id` | KAN-78 | 3 |
| Images for locations and menu items | `POST /v1/upload` | KAN-82 | 3 |
| Menu categories, with reorder | `POST /v1/menu/categories`, `PUT /v1/menu/categories/reorder`, `PUT`, `DELETE /v1/menu/categories/:id` | KAN-87 | 4 |
| Menu items, with reorder and availability | `GET`, `POST /v1/menu/items`, `PUT /v1/menu/items/reorder`, `PUT`, `DELETE /v1/menu/items/:id`, `PATCH /v1/menu/items/:id/availability` | KAN-88 | 4 |
| Modifier groups and choices | `GET`, `POST /v1/menu/modifiers`, `PUT`, `DELETE /v1/menu/modifiers/:id`, `POST`, `DELETE /v1/menu/items/:itemId/modifiers...`, `POST`, `PUT`, `DELETE /v1/menu/modifier-choices...` | KAN-89 | 4 |
| Coupons: list, create, edit, archive, stats, usage, export | `GET`, `POST /v1/coupons`, `PUT`, `DELETE /v1/coupons/:id`, `GET /v1/coupons/:id/stats`, `/usages`, `/usages/export`, `/location/:location_id` | KAN-101 | 5 |
| Orders: list, detail, analytics | `GET /v1/orders`, `/analytics`, `/:id` | KAN-97 | 5 |
| Change order status, mark paid, cancel | `PATCH /v1/orders/:id/status`, `/payment-received`, `PUT /v1/orders/:id/cancel` | KAN-98 | 5 |
| Assign a driver, driver notes, prep time | `PATCH /v1/orders/:id/assign-driver`, `/driver-notes`, `/preparation-time` | KAN-99 | dropped |
| Refunds: quote, refund, history | `POST /v1/orders/:id/refund/quote`, `/refund`, `GET /v1/orders/:id/refunds` | KAN-117 | 6 |
| Integrations: Stripe, maps and other providers per location | `GET /v1/locations/:id/integrations`, `PUT`, `DELETE /v1/locations/:id/integrations/:provider`, `POST .../test` | KAN-145 | 9 |
| Reviews: add, edit, hide; Google sync | `POST /v1/reviews`, `PUT`, `DELETE /v1/reviews/:id`, `POST /v1/locations/:id/reviews/sync` | KAN-148 (sync after go-live) | 9 |
| Loyalty settings, members, ledger, rewards, tiers, campaigns | `/v1/loyalty/settings`, `/stats`, `/members...`, `/transactions...`, `/redemptions...`, `/rewards...`, `/tiers...`, `/campaigns...` | KAN-126 to KAN-131 | 7, deferred |

### Kitchen and printer status

| Step | Legacy call | Story | Phase |
| --- | --- | --- | --- |
| Incoming orders | `GET /v1/orders` | KAN-97 | 5 |
| Live order feed | `GET /v1/orders/events` | KAN-107 | deferred; the kitchen screen refreshes the order list instead |
| Accept, prepare, ready, complete | `PATCH /v1/orders/:id/status` | KAN-98 | 5 |
| Automatic printing of new orders | none (printed by the backend) | KAN-141 | 8 |
| Reprint an order and test print | `POST /v1/printing/orders/:orderId/print`, `POST /v1/locations/:id/printer-settings/test-print` | KAN-141 | 8 |
| Printer settings and preview | `GET`, `PUT /v1/locations/:id/printer-settings`, `POST .../preview` | KAN-140 | 8 |
| Printer online or offline, and its problems | `GET /v1/locations/:id/printer-status`, `GET /v1/printing/printer-status` | KAN-139 | 8 |
| Send an ad hoc order or raw print bytes to a printer | `POST /v1/printing/orders`, `POST /v1/printing/print` | none | gap |

### Platform console

| Step | Legacy call | Story | Phase |
| --- | --- | --- | --- |
| Operator sign in, first password, current operator | `POST /v1/platform/auth/login`, `/set-password`, `GET /v1/platform/auth/me` | KAN-155, KAN-164 | 10 |
| Operator two-step sign in | none in legacy | KAN-199 | 10 |
| Brands: list, create, view, edit, profile | `GET`, `POST /v1/platform/tenants`, `GET`, `PATCH /v1/platform/tenants/:id`, `PATCH .../profile` | KAN-156 | 10 |
| Brand members and invites | `POST /v1/platform/tenants/:id/members`, `PATCH .../members/:userId`, `POST .../invites` | KAN-157 | 10 |
| Brand domains | `POST /v1/platform/tenants/:id/domains`, `PATCH`, `DELETE .../domains/:domainId` | KAN-158 | 10 |
| Brand locations | `POST /v1/platform/tenants/:id/locations`, `GET`, `PATCH .../locations/:locationId` | KAN-159 | 10 |
| Location categories | `GET`, `POST .../locations/:locationId/categories`, `PATCH`, `DELETE .../categories/:categoryId` | KAN-160 | 10 |
| Location integrations | `GET .../locations/:locationId/integrations`, `PUT`, `DELETE .../integrations/:provider`, `POST .../test` | KAN-161 | 10 |
| Plans and location billing | `GET`, `POST /v1/platform/plans`, `PATCH .../plans/:planId`, `GET`, `PUT .../locations/:locationId/billing` | KAN-162 | 3 |
| Audit trail view | none in legacy | KAN-163 | dropped |

## Not called by a UI

Provider webhooks are called by Stripe and DoorDash, not by a UI: `POST /v1/stripe/webhook` and
`/webhook/:locationId` (KAN-114, phase 6), `POST /v1/doordash/webhook` and `/webhook/:locationId`
(KAN-151, deferred). The legacy reCAPTCHA config, `GET /v1/locations/:id/recaptcha-config`, is
dropped with reCAPTCHA (KAN-59 is Turnstile only).

## Gaps

Each gap waits on the owner's decision before its phase starts.

| Gap | Flow | Phase | Proposal |
| --- | --- | --- | --- |
| An admin viewing a customer's saved addresses | Brand admin | 3 | Drop: order detail already shows the delivery address. Otherwise add it to KAN-70 |
| Sending an ad hoc order or raw bytes to a printer | Kitchen and printer status | 8 | Drop: reprint and test print in KAN-141 cover the kitchen screens |
| A live printer offline alert (KAN-139 asks for a live update event, and live events in KAN-107 are deferred) | Kitchen and printer status | 8 | The printer status screen refreshes the status instead until KAN-107 is picked up |
