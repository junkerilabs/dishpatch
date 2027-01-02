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
| `GET /api/v1/locations/{id}/order-times`, `/catering`, `/catering-menu` | anyone |
| `GET /api/v1/locations/{id}/gift-card-offer` | anyone |
| `POST /api/v1/locations/{id}/gift-card-purchases`, `POST /api/v1/gift-cards/balance` (buying a gift card on the website, and what is left on one by its code, KAN-500) | anyone, with a Turnstile token |
| `GET /api/v1/gift-card-purchases/{id}` (whether it is paid; the code is never in the answer) | whoever has the purchase's id, which only its buyer's browser gets |
| `GET /api/v1/site-design` (published website design) | anyone |
| `GET /api/v1/site-design/scripts?page=`, `GET .../order-scripts` (custom scripts that are on) | anyone |
| `GET /api/v1/site-design/previews/{token}` | whoever holds a preview link less than an hour old |
| `POST /api/v1/locations/{id}/delivery-check` | anyone, rate limited |
| `POST /api/v1/auth/device` (a paired device signs in, KAN-362) | whoever holds the device's credential, rate limited |
| `POST /api/v1/auth/device/pairing` (a new device is paired with a code from the admin, KAN-386) | whoever holds a code less than 15 minutes old that nobody used, rate limited |
| Sign-up, sign-in, refresh, logout, password forgot and reset, email confirm and verify | anyone |
| `POST /api/v1/auth/passkey/options`, `POST /api/v1/auth/passkey` (sign in with a passkey) | anyone, rate limited |
| `POST /api/v1/auth/app/login`, `/passkey/options`, `/passkey`, `/refresh`, `/logout` (an app signs a person in and keeps them signed in, KAN-364) | any app, never a browser; signing in is rate limited |
| `GET /api/v1/restaurant-lookup?address=` (an app finds the restaurant to name, KAN-364) | anyone, rate limited |
| `POST /api/v1/restaurant-lookup` (a new device finds the restaurant that made its pairing code, KAN-386) | whoever holds a code less than 15 minutes old that nobody used, rate limited |
| `GET /.well-known/oauth-authorization-server`, `POST /oauth2/register`, `GET /oauth2/authorize` (an outside program describes itself and asks to be let in, KAN-372) | anyone, the last two rate limited; closed until `PROGRAM_APPROVAL_PAGE` is set |
| `POST /oauth2/token`, `POST /oauth2/revoke` (an outside program gets its next tokens or gives them back, KAN-372) | a registered program that holds a code with its proof, or a refresh token, rate limited |
| `GET /.well-known/oauth-protected-resource`, and the same with `/mcp` (where a chat assistant finds the sign-in, KAN-396) | anyone; closed until `PROGRAM_APPROVAL_PAGE` is set |
| `POST /mcp` (a chat assistant asks about the restaurant, KAN-396) | a connected program with its own token, for the owner or manager who let it in, rate limited; no other token |
| `POST /api/v1/orders/lookup/{token}/phones` (a guest's phone follows one order, KAN-414) | whoever holds that order's private link, rate limited |
| `DELETE /api/v1/phones/{phoneId}` (no more messages to a phone, KAN-371) | whoever has the phone's random id, which only the app on it got, rate limited |
| `POST /api/v1/locations/{id}/order-quotes` | a guest or a customer, rate limited |
| `POST /api/v1/locations/{id}/orders` | a guest, or a customer with a confirmed email |

## Customers

| Endpoint | Rule |
| --- | --- |
| `/api/v1/me/addresses/**` | customer with a confirmed email, own addresses only |
| `GET /api/v1/me/export` | customer with a confirmed email, own data only |
| `POST /api/v1/me/deletion` | customer with a confirmed email and the current password, own account only |
| `/api/v1/loyalty/me/**` | customer with a confirmed email |
| `POST /api/v1/me/email/verification` | any signed-in user, sends a new confirmation link |

A new customer gets a link to confirm their email at sign-up (KAN-241). Until they confirm it and
sign in again (or refresh), the access token's `email_verified` claim is false and placing an order,
booking a table, saved addresses and loyalty answer 403 with `EMAIL_NOT_VERIFIED`. Signing up with a taken address
answers the same as a new one and emails only the address's owner. An unconfirmed customer account
is removed after `UNVERIFIED_ACCOUNT_LIFETIME` (7 days) unless an order or loyalty record names it.

## Any signed-in user

| Endpoint | Rule |
| --- | --- |
| `POST /api/v1/me/phones` (messages on a phone, KAN-371) | for themselves only |
| `/api/v1/me/passkeys/**` | own passkeys only; adding one needs the current password and a confirmed email |

## Any staff member

| Endpoint | Rule |
| --- | --- |
| `PUT /api/v1/me/pin` (the PIN for paired tills, KAN-363) | staff, managers and owners, own PIN only |
| `GET`/`PUT /api/v1/me/push-preferences` (what they are told about on their phones, KAN-371) | staff, managers and owners, own choices, only at locations where they work; card disputes only for owners |
| `/api/v1/me/authenticator/**` | staff, managers and owners, own authenticator app only; also open while the restaurant requires one and the person has none yet |

An owner, manager or staff member can add an authenticator app to their account (KAN-182). Sign-in
then also needs its code, or one of ten recovery codes. An owner can require it from all staff: a
person without one still signs in, but their access token carries no roles until they set it up, so
it opens only their own account.

## Paired devices

A till or a kitchen screen signs in as itself, not as a person (KAN-362). A manager or an owner
pairs it to one location, signed in on the device or with a code. They make the code in the admin,
under the bot check on their own sign-in, and type it on the device, which needs no password and no
check (KAN-386). It has eight letters and digits, works once for 15 minutes and only while whoever
made it may still pair devices, is kept as a hash, and few can be tried a minute. The device gets a
credential, kept here only as a hash, which it exchanges for access tokens as short-lived as a
person's. The token names the device, its kind and its location. `DeviceAccessRules` lists what each
kind reaches; every other endpoint is refused, the public ones included, and so is any other
location. Unpairing stops the device's next request.

Two more kinds are programs that nobody works at (KAN-433): `TILL_LINK`, beside a till that is not
ours, and `ORDER_READER`, which reads the emails that marketplaces and other websites send. They
send in the orders that a restaurant gets there. `ORDER_READER` reads no guest, dish or report, and
of the orders from those places only their numbers, times and totals, where an email doesn't match
(KAN-443);
`TILL_LINK` reads the orders that still have to go into that till, with the guest's details as that
till keeps them (KAN-439), and no others. A location has
one of each at most, and they take no place in its device limit. A program that also passes our
orders on to that till is paired as a till instead, because only a till lets a person in with a PIN,
and may send orders in as well: it can add one that nobody paid here, and still take no money, change
none of ours and read none without that PIN.

| Endpoint | Till | Kitchen screen | Order program |
| --- | --- | --- | --- |
| `GET /api/v1/device` (what it is paired as) | yes | yes | yes |
| `GET /api/v1/locations/{id}` | yes, own location | yes, own location | yes, own location |
| `GET /api/v1/locations/{id}/menu` | yes, own location | yes, own location | yes, own location |
| `GET /api/v1/locations/{id}/kitchen-setup` (stations and late times, KAN-369) | yes, own location | yes, own location | no |
| `GET /api/v1/locations/{id}/dining-setup` (tables and courses, KAN-485) | yes, own location | yes, own location | no |
| `PUT /api/v1/locations/{id}/menu-items/{id}/sold-out`, `.../modifier-choices/{id}/sold-out` (KAN-368) | yes, own location | yes, own location | no |
| `GET /api/v1/locations/{id}/kitchen-tickets`, `.../bumped`, `PUT .../kitchen-tickets/{orderId}/lines/{lineId}/done`, `PUT .../{orderId}/priority` and `POST .../{orderId}/print` (KAN-451), `POST .../{orderId}/start` (KAN-383), `.../bump`, `.../recall` (KAN-370) | no | yes, own location | no |
| `GET /api/v1/locations/{id}/order-events` (the live stream, KAN-370) | yes, own location | yes, own location | no |
| `GET /api/v1/device/staff` (who can enter a PIN there, KAN-363) | yes | no | no |
| `POST /api/v1/device/pin-sign-in` (lets a person in with their PIN, KAN-363) | yes | no | no |
| `POST /api/v1/device/time-punches` (what people pressed at the time clock while the till had no connection, KAN-495) | yes, for anyone who works at its location | no | no |
| `PUT /api/v1/locations/{id}/external-orders/{channel}/{externalId}` (an order that was made somewhere else, KAN-436) | yes, own location | no | yes, own location; the orders of another till not from `ORDER_READER` |
| `PUT`, `DELETE /api/v1/locations/{id}/kitchen-receipts` (which orders the kitchen has, from a program paired as a till, KAN-462), `GET .../missing` (the numbers of those it lacks) | yes, own location | no | no |
| `GET /api/v1/locations/{id}/email-order-sources` (which places' emails bring orders, KAN-444) | no | no | `ORDER_READER` only, own location |
| `POST /api/v1/locations/{id}/email-order-comparisons` (its emails beside the orders that came in, KAN-443) | no | no | `ORDER_READER` only, own location |
| `POST /api/v1/device/check-ins` (the program runs, and what keeps it from working, KAN-440) | yes | no | yes |
| `GET /api/v1/locations/{id}/program-warnings` (the paired programs that stopped, KAN-440) | yes, own location | yes, own location | no |
| `GET /api/v1/locations/{id}/other-till-orders`, `PUT .../{orderId}`, `GET .../needing-person`, `POST .../{orderId}/answer` (our orders on their way into a till that is not ours, KAN-439) | yes, own location | no | `TILL_LINK` only, own location |
| `GET /api/v1/locations/{id}/caller-id`, `POST /api/v1/locations/{id}/calls` (what the till hears on the phone line; the answer says nothing of the caller) | yes, own location | no | no |

A kitchen screen starts an order (preparing) and finishes it (ready), and moves it nowhere else: it
can't cancel or refund. It prints kitchen tickets and no receipt, which may say how to reach a guest.
A ticket carries the name on the order and no phone, email or address, and
the live stream carries ids and states only (KAN-383). Each screen holds up to
`LIVE_ORDERS_MAX_STREAMS_PER_DEVICE` live streams, counted for that screen alone.

### People on a paired till

Staff, managers and owners choose a PIN of four to six digits (`PUT /api/v1/me/pin`, KAN-363). An
owner or a manager also adds employees with a name and a PIN and no email, who have no password and
so sign in nowhere else (KAN-495). A PIN
works only on a paired till of a location they work at, and signs them in there as themselves for
15 minutes. That token opens the list below and nothing else, with the person's own role, and only
at the till's location, for an owner too. Unpairing the till, disabling the person or changing their
role stops it at the next request.

| Endpoint | Anyone who works at the till's location |
| --- | --- |
| `GET /api/v1/locations/{id}`, `.../menu`, `.../kitchen-setup`, `.../order-events` | yes |
| `GET /api/v1/orders`, `/orders/upcoming`, `/orders/status-counts`, `/orders/{id}`, `/orders/{id}/events` | yes |
| `PUT /api/v1/locations/{id}/printers/{id}/stations` (the stations a kitchen printer prints for, KAN-389) | no | yes, own locations | yes |
| `GET /api/v1/locations/{id}/staff-menu`, `POST .../staff-order-quotes`, `POST .../staff-orders` (taking an order, KAN-367), `PUT .../removed-offline-orders/{id}` (an offline order that a till gave up) | yes |
| `PUT /api/v1/locations/{id}/menu-items/{id}/sold-out`, `.../modifier-choices/{id}/sold-out` (KAN-368) | yes |
| `GET /api/v1/locations/{id}/online-orders` | yes |
| `PUT /api/v1/locations/{id}/online-orders` (pausing the website's orders and starting them again, KAN-497) | managers and owners |
| `GET /api/v1/locations/{id}/day-sales`, `POST .../day-sales/print-jobs` (KAN-496) | their own sales; managers and owners everyone's |
| `GET /api/v1/locations/{id}/kitchen-tickets`, `.../bumped`, and marking lines, priority, print, start, bump and recall (KAN-370, KAN-383, KAN-451) | yes |
| `GET /api/v1/locations/{id}/other-till-orders/needing-person`, `POST .../{orderId}/answer` (orders that did not get into a till that is not ours, KAN-439), `GET /api/v1/locations/{id}/program-warnings` (KAN-440) | yes |
| `PATCH /api/v1/orders/{id}/status` | yes; cancelling an order that was taken at a till, holds a card payment or was handed over once takes a manager, an owner or an approval |
| `POST /api/v1/orders/{id}/status/undo` (taking back ready, sent out or handed over, for 24 hours) | yes; where the handover was the only record of the payment, a manager or an owner |
| `PUT /api/v1/orders/{id}/staff-order` (changing an order that staff took, until it is handed over) | yes |
| `GET /api/v1/locations/{id}/dining-setup` (tables and courses, KAN-485) | yes |
| `PUT /api/v1/orders/{id}/table` (where its guests sit and how many they are, until it is served), `POST /api/v1/orders/{id}/course-sends` (the kitchen starts a held course, KAN-486) | yes |
| `POST /api/v1/orders/{id}/moved-lines` (dishes to another unpaid check, or two checks put together, KAN-489) | yes |
| `PUT /api/v1/orders/{id}/taken-out`, `PUT /api/v1/orders/{id}/bill` (what is at the table already, KAN-485) | yes |
| `GET`, `PUT` and `DELETE /api/v1/locations/{id}/table-sittings` (guests who did not order yet, and tables that stand together, KAN-485) | yes |
| `PUT /api/v1/orders/{id}/service-charge` (KAN-492) | yes; taking off one that a large group gets by itself takes a manager, an owner or an approval |
| `POST /api/v1/locations/{id}/customer-searches` (a customer to put on an order; masked, at most eight, no whole list, rate limited) | yes |
| `GET /api/v1/locations/{id}/caller-id`, `POST .../call-searches`, `GET .../calls/{id}` (who called; numbers are masked in the list, but for today's calls and missed ones, and whole in one call, rate limited) | yes |
| `PUT /api/v1/locations/{id}/caller-id` (whether the location's tills show who is calling) | managers and owners |
| `PUT /api/v1/locations/{id}/calls/{id}/customer`, `.../order`, `.../settled` (who the caller is, the order taken from the call, and that nobody has to call back) | yes |
| `GET /api/v1/locations/{id}/customers/{id}/orders` (what a guest had there before and where it went, for the next order; no email or phone, KAN-494) | yes |
| `PUT`, `DELETE /api/v1/orders/{id}/staff-discount` (KAN-376) and `/api/v1/orders/{id}/lines/{lineId}/staff-discount` (KAN-490) | yes; more than the location's limit takes a manager, an owner or an approval |
| `PUT`, `DELETE /api/v1/orders/{id}/tax-exemption` (KAN-491) | yes; taking the tax off takes a manager, an owner or an approval |
| `GET`, `PUT`, `DELETE /api/v1/orders/{id}/rewards` and `PUT`, `DELETE /api/v1/orders/{id}/coupon` (KAN-499) | yes |
| `PATCH /api/v1/orders/{id}/requested-time`, `POST /api/v1/locations/{id}/orders/{id}/print-jobs` | yes |
| `POST /api/v1/locations/{id}/drawer-sessions`, `GET .../drawer-sessions/current` (the till's own drawer, KAN-375) | yes |
| `POST /api/v1/locations/{id}/drawer-sessions/current/movements` (cash in or out without a sale, KAN-377) | putting cash in; taking it out or opening the drawer for no sale takes a manager, an owner or an approval |
| `POST /api/v1/locations/{id}/drawer-sessions/{id}/close` | the till's own drawer, with a manager, an owner or an approval; a manager or an owner closes any drawer of the location, also signed in with a password |
| `GET /api/v1/locations/{id}/drawer-sessions/last-closed` (when the till's last one was closed, and nothing it came to) | yes |
| `POST /api/v1/locations/{id}/drawer-sessions/{id}/reopen` (KAN-498) | the till's last drawer, with a manager, an owner or an approval |
| `GET /api/v1/locations/{id}/drawer-sessions/{id}`, `POST .../print-jobs` (what it came to) | managers, owners, and whoever closed it |
| `POST /api/v1/orders/{id}/cash-payments` (into the till's open drawer, KAN-375) | yes |
| `POST /api/v1/orders/{id}/card-machine-payments` (charged on the restaurant's own card machine; no card number comes in) | yes |
| `POST /api/v1/orders/{id}/delivery-service-payments` (paid to Grubhub, DoorDash or Uber Eats; charges nothing) | yes |
| `GET /api/v1/locations/{id}/custom-tenders`, `POST /api/v1/orders/{id}/custom-tender-payments` (paid with the restaurant's own way to pay, KAN-461; charges nothing) | yes |
| `POST /api/v1/orders/{id}/till-payments`, `.../till-payments/quote` (a part of an order, in cash, by card, with the restaurant's own way to pay or a gift card), `PUT .../till-payments/{id}/tip` (a tip on the card machine) | yes |
| `POST /api/v1/orders/{id}/till-payments/{id}/returns` (the difference after an order came to less, or a part paid another way) | managers and owners; above the managers' refund limit, an owner |
| `POST /api/v1/orders/{id}/till-payments/{id}/correction` (how a payment was really made; no money moves) | managers and owners |
| `GET /api/v1/locations/{id}/card-readers`, `POST /api/v1/orders/{id}/reader-payments`, `GET .../reader-payments`, `GET .../reader-payments/{id}`, `POST .../reader-payments/{id}/again`, `.../cancel` (a guest's card on a Stripe reader, KAN-374; no card number comes in) | yes |
| `POST`, `DELETE /api/v1/locations/{id}/card-readers` (pairing a reader and taking it away) | managers and owners |
| `POST /api/v1/orders/{id}/card-reader-refunds` (Stripe sends the money back to the card) | managers and owners; above the managers' refund limit, an owner |
| `GET /api/v1/gift-cards/settings`, `POST /api/v1/locations/{id}/gift-cards`, `.../gift-cards/lookup`, `.../gift-cards/{id}/additions`, `.../gift-cards/{id}/print-jobs` (selling a gift card, finding one by its code, adding to it and printing its slip, KAN-500) | yes |
| `POST /api/v1/locations/{id}/gift-cards/{id}/payouts` (money for what is left on a gift card) | managers and owners; above the managers' refund limit, an owner |
| `GET /api/v1/orders/{id}/refunds`, `POST .../refunds/quote`, `POST .../cash-refunds` (out of the till's open drawer, KAN-375), `POST .../card-machine-refunds`, `POST .../delivery-service-refunds`, `POST .../custom-tender-refunds` (what was given back outside the till), `POST .../gift-card-refunds` (back on the gift card, KAN-500) | managers and owners; above the managers' refund limit, an owner |
| `POST /api/v1/device/approvals` (a manager enters their PIN for one action) | yes |
| `POST /api/v1/orders/{id}/receipt-emails` (to the address the order was placed with, or to another that is not kept, KAN-493) | yes |
| `GET /api/v1/locations/{id}/printers` (whether each can print) | yes |
| `POST /api/v1/locations/{id}/printers/{id}/test-print` | managers and owners |
| `DELETE /api/v1/device` (unpairs the till they are on, KAN-381) | managers and owners |
| `GET /api/v1/me/time-clock`, `POST /api/v1/me/time-clock/punches` (clocking in and out, breaks and their hours, KAN-495) | yes, their own only, owners too |

An approval works once, within five minutes, for the person who asked, the action, the order and the
amount it names. The till asks for a PIN and no name, so wrong PINs are counted on the till: five within 15
minutes lock PIN entry there until a manager or an owner unlocks it. PINs are stored as keyed hashes,
and the API never gives them out: a till that works without a connection keeps its own check of the
PINs that worked on it. The audit log records who chose a PIN, signed in, approved something,
or locked or unlocked a till, and keeps the till beside everything done on it.

## Staff administration

| Endpoint | Staff | Manager | Owner |
| --- | --- | --- | --- |
| `GET /api/v1/admin/locations`, `GET`/`PUT /api/v1/admin/locations/{id}` | no | yes, own locations; the tax rate, restaurant fee, terms and privacy policy must stay as they are (`OWNERS_ONLY`) | yes |
| `GET`/`POST /api/v1/admin/locations/{id}/devices`, `POST .../device-pairing-codes`, `DELETE .../devices/{id}`, `DELETE .../devices/{id}/pin-lock`, `GET .../device-limit` (paired devices, KAN-362, KAN-363, KAN-386) | no | yes, own locations | yes |
| `GET /api/v1/admin/locations/{id}/time-clock`, `.../time-sheet`, `.../time-sheet/export`, `.../time-clock-settings`, `GET /api/v1/admin/time-entries/{id}` (people's hours, KAN-495; the export may hold more locations than one, KAN-512) | no | yes, own locations | yes; the export is audited for each location in it |
| `GET /api/v1/admin/locations/{id}/labor-cost`, and the `PAY` column of the time sheet's export (what the hours cost beside the sales, KAN-513) | no | only a manager whom an owner allows it (`PAY_NOT_ALLOWED`), own locations; never on a till | yes, not on a till; the export is audited |
| `POST /api/v1/admin/locations/{id}/time-entries`, `PUT /api/v1/admin/time-entries/{id}`, `POST .../{id}/removal` (corrections, each with a reason) | no | yes, own locations, and never their own hours (`OWN_TIMES`) | yes, audited |
| `PUT /api/v1/admin/locations/{id}/time-clock-settings` (overtime, the first day of the week, breaks) | no | no | yes |
| `GET /api/v1/admin/extras` (the till, the kitchen screen and the app: what the restaurant has and pays, KAN-412) | no | no | yes |
| `GET /api/v1/admin/billing` (plan and billing state) | no | yes, own locations | yes |
| `POST /api/v1/admin/locations` (open a location) | no | no | yes |
| `DELETE /api/v1/admin/locations/{id}` (archive) | no | no | yes |
| Location hours, special hours, closure, geocode, maps config | no | yes | yes |
| Location delivery zones and announcements | no | yes | yes |
| `GET`/`PUT /api/v1/admin/locations/{id}/catering-settings` | no | yes, own locations | yes |
| `PUT /api/v1/menu/items/{id}/catering`, `/menu/categories/{id}/catering` | no | yes, own locations' menu | yes |
| `GET /api/v1/locations/{id}/staff-menu`, `POST .../staff-order-quotes`, `POST .../staff-orders` (taking an order for a guest, KAN-367), `PUT .../removed-offline-orders/{id}` | yes, own locations; any other is not found | yes, own locations | yes |
| `PUT /api/v1/orders/{id}/staff-order` (changing an order that staff took, until it is paid; items with a name and price of their own only at a paired till) | yes, own locations | yes, own locations | yes |
| `PUT /api/v1/locations/{id}/menu-items/{id}/sold-out`, `.../modifier-choices/{id}/sold-out` (sold out at that location, or back; an item a manager hid stays hidden, KAN-368) | yes, own locations | yes, own locations | yes |
| `GET /api/v1/locations/{id}/kitchen-setup` (stations, what each makes, late times, KAN-369) | yes, own locations | yes, own locations | yes |
| `PUT /api/v1/locations/{id}/kitchen-setup` | no | yes, own locations | yes |
| `GET /api/v1/locations/{id}/dining-setup` (rooms, tables and courses, KAN-485) | yes, own locations | yes, own locations | yes |
| `PUT /api/v1/locations/{id}/dining-setup` | no | yes, own locations | yes |
| `PUT /api/v1/orders/{id}/table`, `POST /api/v1/orders/{id}/course-sends` (moving guests, sending a held course; KAN-485, KAN-486) | yes, own locations | yes, own locations | yes |
| `POST /api/v1/orders/{id}/moved-lines` (dishes to another unpaid check, or two checks put together, KAN-489) | yes, own locations | yes, own locations | yes |
| `PUT /api/v1/orders/{id}/service-charge` (adding the service charge or taking it off, KAN-492) | yes, own locations; taking off one that a large group gets by itself takes a manager's approval | yes, own locations | yes |
| `GET /api/v1/locations/{id}/custom-tenders` (the restaurant's own ways to pay, KAN-461) | yes, own locations | yes, own locations | yes |
| `GET`, `PUT /api/v1/locations/{id}/email-order-sources` (which orders come in by email, KAN-444) | no | yes, own locations | yes |
| `PUT /api/v1/locations/{id}/custom-tenders` | no | yes, own locations | yes |
| `GET /api/v1/gift-cards/settings` (whether tills sell gift cards, KAN-500) | yes | yes | yes |
| `PUT /api/v1/gift-cards/settings` | no | no | yes |
| `GET /api/v1/gift-cards`, `GET .../{id}`, `PUT .../{id}/blocked`, `POST .../{id}/replacement`, `.../online-refund`, `.../emails` (the restaurant's gift cards, which pay at all its locations; codes are never listed) | no | yes | yes |
| `GET /api/v1/locations/{id}/gift-cards/report` | no | yes, own locations | yes |
| `GET /api/v1/locations/{id}/card-readers` (the Stripe readers at the counter, KAN-374) | yes, own locations | yes, own locations | yes |
| `POST`, `DELETE /api/v1/locations/{id}/card-readers` | no | yes, own locations | yes |
| `GET /api/v1/locations/{id}/kitchen-tickets`, `.../bumped`, `PUT .../kitchen-tickets/{orderId}/lines/{lineId}/done`, `.../{orderId}/priority`, `POST .../{orderId}/start`, `.../bump`, `.../recall`, `.../print` (the kitchen's tickets, KAN-370, KAN-383, KAN-451) | yes, own locations | yes, own locations | yes |
| `GET /api/v1/locations/{id}/other-till-orders/needing-person`, `POST .../{orderId}/answer` (KAN-439), `GET /api/v1/locations/{id}/program-warnings` (KAN-440) | yes, own locations | yes, own locations | yes |
| `POST /api/v1/orders/{id}/status/undo` (taking back ready, sent out or handed over, for 24 hours) | yes, own locations; not where the handover was the only record of the payment | yes, own locations | yes |
| `GET /api/v1/orders/upcoming`, `PATCH /api/v1/orders/{id}/requested-time` | yes, own locations | yes, own locations | yes |
| `POST /api/v1/orders/{id}/receipt-emails` (KAN-351) | yes, own locations | yes, own locations | yes |
| `PATCH /api/v1/orders/{id}/status` | yes, own locations; cancelling an order that was taken at a till, holds a card payment or was handed over once takes a manager's approval (KAN-363, KAN-376) | yes, own locations | yes |
| `PUT`, `DELETE /api/v1/orders/{id}/staff-discount` and `/api/v1/orders/{id}/lines/{lineId}/staff-discount` (on an order staff took, until it is paid) | yes, own locations; more than the location's limit takes a manager's approval | yes, own locations | yes |
| `PUT`, `DELETE /api/v1/orders/{id}/tax-exemption` (on an order staff took, until it is paid, KAN-491) | yes, own locations; taking the tax off takes a manager's approval | yes, own locations | yes |
| `GET`, `PUT`, `DELETE /api/v1/orders/{id}/rewards` and `PUT`, `DELETE /api/v1/orders/{id}/coupon` (the guest's points, a reward or a coupon on an order staff took, until somebody pays, KAN-499) | yes, own locations | yes, own locations | yes |
| `PUT /api/v1/admin/locations/{id}/staff-discount-limit` (what staff take off without a manager, KAN-376) | no | no | yes |
| `GET`, `PUT /api/v1/admin/locations/{id}/take-off-approval` (whether staff need a manager to take a dish off that the kitchen has, KAN-508) | no | no | yes |
| Location reservation settings and blocked times | no | yes, own locations | yes |
| `GET /api/v1/locations/{id}/reservations`, `POST /api/v1/locations/{id}/phone-reservations`, `GET`/`PUT /api/v1/locations/{id}/reservations/{id}`, `PATCH .../status` | yes, own locations | yes, own locations | yes |
| `GET`, `PUT /api/v1/locations/{id}/caller-id` (whether tills show who is calling; off until switched on) | read, own locations | yes, own locations | yes |
| `GET /api/v1/locations/{id}/contact-messages` | yes, own locations | yes, own locations | yes |
| `GET /api/v1/locations/{id}/catering-inquiries`, `GET .../{id}`, `PATCH .../{id}/status` | yes, own locations | yes, own locations | yes |
| `GET /api/v1/admin/users`, `GET /api/v1/admin/users/{id}` | no | yes: owners, and people at their own locations or at none yet; never customers | yes |
| `POST /api/v1/admin/users/invitations` | no | yes, as staff only | yes, any staff role |
| `POST /api/v1/admin/users` (an employee with a name and a PIN, without an email, KAN-495) | no | yes, at their own locations | yes |
| `PUT /api/v1/admin/users/{id}/pin` (KAN-495) | no | only of staff who work only at their locations | of managers and staff, never an owner's |
| `PUT /api/v1/admin/users/{id}/employee-number` (what payroll knows a person by, KAN-512) | no | only of staff who work only at their locations | yes, their own too |
| `GET`, `POST /api/v1/admin/users/{id}/pay-rates`, `DELETE .../{rateId}` (what a person earns by the hour, KAN-513) | no | only a manager whom an owner allows it (`PAY_NOT_ALLOWED`), for people at their own locations; they set that of staff who work only there, never their own | yes, audited |
| `PUT /api/v1/admin/users/{id}/pay-access` (lets a manager see and set pay; it ends with the role, KAN-513) | no | no | yes, audited |
| `PUT /api/v1/admin/users/{id}/email` (for an employee who has none; sends the invitation, KAN-495) | no | for people who work only at their locations | yes |
| `PUT /api/v1/admin/users/{id}/role` | no | only to staff, for people who work only at their locations | yes, any staff role |
| `PUT /api/v1/admin/users/{id}/status` | no | yes, not on owners, for people who work only at their locations; only an owner enables a manager again | yes |
| `DELETE /api/v1/admin/users/{id}/authenticator` | no | yes, not on owners, for people who work only at their locations | yes, not their own |
| `GET`/`PUT /api/v1/admin/sign-in-settings` | no | no | yes; requiring an app needs one of their own first |
| `GET /api/v1/admin/program-access-settings`, `PUT` the same (outside programs on or off, KAN-372) | no | read only | yes |
| `POST /api/v1/admin/program-requests/review`, `.../approval`, `.../refusal` (KAN-372) | no | yes, for themselves | yes, for themselves |
| `GET /api/v1/admin/program-connections`, `DELETE .../{id}` (KAN-372) | no | their own | yes |
| `GET /api/v1/admin/program-calls` (what connected programs asked for, KAN-399) | no | for themselves | yes |
| `GET /api/v1/audit-events` | no | no | yes |
| `GET /api/v1/orders/analytics`, `GET /api/v1/orders/analytics/summary` (also for one channel or way to pay, KAN-379) | no | yes, own locations | yes |
| `GET /api/v1/admin/locations/{id}/payments/payouts`, `…/payouts/{id}`, `…/payments/overview` | no | no | yes |
| `GET /api/v1/admin/locations/{id}/integrations`, `PUT`/`DELETE .../{provider}`, `POST .../{provider}/test` | no | no | yes, audited; secrets are written only and read back masked |
| `GET`/`PUT`/`DELETE /api/v1/admin/locations/{id}/printer-broker` | no | no | yes, audited; the broker is tested before it is used and its password is written only |
| `GET`/`PUT`/`DELETE /api/v1/admin/mail-account`, `POST .../test-emails` (the restaurant's own account for guests' emails, KAN-61) | no | no | yes, audited; the account is tested before it is used and its password is written only |
| `GET /api/v1/refunds` | no | yes, own locations | yes |
| `GET /api/v1/orders/{id}/fee-split` (platform fee, card processing, what the restaurant receives) | no | yes, own locations | yes |
| `GET /api/v1/orders/{id}/disputes`, `GET /api/v1/locations/{id}/disputes` | no | yes, own locations | yes |
| `GET /api/v1/admin/customers`, `GET /api/v1/admin/customers/{id}` | no | yes, own locations; email and phone masked and found only when searched for whole, no address | yes |
| `GET /api/v1/admin/customers/export` | no | no | yes, audited |
| `GET /api/v1/admin/site-design`, `GET .../scripts` (no code), `POST .../preview-links` | no | yes | yes |
| `PUT /api/v1/admin/site-design/draft`, `POST .../publish`, `POST .../image-uploads`, `POST .../images` | no | no | yes |

The website's theme, header, home page top, footer and menu page layout are Dishpatch's to set:
any operator reads and previews them at `/api/v1/platform/tenants/{id}/site-design`, and an
operator administrator changes them with `PUT .../look`, live at once. No restaurant role can
(KAN-311, KAN-343).

An operator administrator also arranges the home page's sections with `PUT .../sections`, live at
once: which show, their order, and new ones without words. That neither changes nor publishes what
the owner wrote (KAN-344).

Only an operator administrator adds, changes and removes HTML blocks, at `.../html-blocks`; adding and
changing one need an authenticator code entered just now. The
server removes scripts, forms and event attributes from them. The owner sees each block's name and
may move or hide it in their draft; a draft that adds or drops one is refused (KAN-345).

Any operator reads a website's custom scripts at `.../scripts`, and one as it was saved from its
activity entry at `.../script-revisions/{id}`. An operator administrator changes them: adding,
changing and switching one on need an authenticator code entered just now, switching off and
removing do not. Managers and owners see each script's name, purpose and whether it is on; the code
is public only while it is on, since the website loads it (KAN-346, KAN-347).

Any operator reads a location's integrations, secrets masked, at
`/api/v1/platform/tenants/{id}/locations/{id}/integrations`; an operator administrator changes and
tests them there, changing and removing with an authenticator code entered just now, and the restaurant's own audit log names the operator (KAN-161).

A location may have `DEVICE_LIMIT_PER_LOCATION` (5 by default) tills and kitchen screens paired at
once, until an operator administrator gives it a limit of its own at
`/api/v1/platform/tenants/{id}/locations/{id}/device-limit`; any operator reads it. Pairing one more
answers 409 `DEVICE_LIMIT_REACHED`. The restaurant's audit log names the operator (KAN-386).

A till, a kitchen screen and the restaurant's own app are paid extras (KAN-412). Any operator reads
them, and what they cost, at `/api/v1/platform/extras`, `/api/v1/platform/tenants/{id}/extras` and
`/api/v1/platform/tenants/{id}/locations/{id}/extras`; an operator with the billing role changes
them, and the restaurant's audit log names the operator. Pairing a device without its extra answers
409 `EXTRA_NOT_ON`. Anyone may ask whether the app is on, in `GET /api/v1/client-config`.

Managers and staff act only at the locations an owner assigned them (KAN-77); owners act at every
one.

## Rules on users (KAN-70)

- Only an owner makes someone a manager or an owner, whether by inviting them, changing their role
  or enabling their disabled account; a manager who tries gets `ROLE_CHANGE_NOT_ALLOWED`. A manager
  invites staff only (KAN-336).
- Nobody changes a user who ranks above them, so a manager cannot demote or disable an owner.
- A manager sees owners, and the staff and managers who share one of their locations or have none
  yet; anyone else, customers included, answers 404. A role and a disable count at every location,
  so changing someone who also works elsewhere is refused with `LOCATION_NOT_ASSIGNED` and left to
  an owner. An owner, not a manager, makes a customer's account a staff account (KAN-276).
- Nobody changes their own role or status through these endpoints.
- Only an account whose owner confirmed the email, or a pending invitation, gets a staff role;
  otherwise the change is refused with `STAFF_EMAIL_NOT_VERIFIED` (KAN-241). Inviting the address of an
  unconfirmed customer account takes the account over for the invited person: its password stops
  working, its sessions end and the invitation link goes to the inbox
  (`UNVERIFIED_ACCOUNT_CLAIMED`). A confirmed account's address is refused with
  `USER_ALREADY_EXISTS`.
- The restaurant always keeps at least one active owner: demoting or disabling the last one is
  refused with `LAST_OWNER`.
- The caller's role is read from the database at the time of the request, not from the access
  token, so a demotion counts at once.
- A role change or a disable ends every session of that user and is written to the audit log
  (`ROLE_GRANTED`, `ROLE_REVOKED`, `USER_DISABLED`, `USER_ENABLED`, `USER_INVITED`).

## Operators inside a restaurant (KAN-349)

An operator can work inside one restaurant for up to an hour, on the restaurant's own endpoints and
under their own name. They start it at `POST /api/v1/platform/tenants/{id}/operator-access` with a
reason and an authenticator code entered within the last five minutes, and get a token for that
restaurant only. A code for a later step goes to `POST /api/v1/operator-access/step-up`; leaving is
`DELETE /api/v1/operator-access`.

| Endpoint | Support | Billing | Administrator |
| --- | --- | --- | --- |
| `GET /api/v1/admin/locations`, `GET .../{id}` | yes | yes | yes |
| `GET /api/v1/menu/categories`, `/menu/items`, `/menu/modifier-groups`, and where each item and group is offered | yes | yes | yes |
| `GET /api/v1/orders`, `/orders/upcoming`, `/orders/status-counts`, `/orders/{id}`, `/orders/{id}/fee-split`, `/orders/{id}/refunds`, `/orders/{id}/disputes`, `/refunds`, `/locations/{id}/disputes` | yes | yes | yes |
| `GET /api/v1/locations/{id}/order-events`, `/orders/{id}/events` (live order streams, KAN-406) | yes | yes | yes |
| `GET /api/v1/admin/locations/{id}/payments/account` (whether the location can take cards, and what Stripe still needs) | yes | yes | yes |
| `GET /api/v1/admin/locations/{id}/payments/overview`, `/payments/payouts`, `/payments/payouts/{payoutId}` (KAN-409) | no | yes | yes |
| `GET /api/v1/admin/customers`, `GET .../{id}` | yes, emails and phones masked in the list | yes, same | yes, same |
| `POST /api/v1/orders/{id}/receipt-emails` (send the receipt again) | yes | yes | yes |
| `POST /api/v1/orders/{id}/refunds/quote` | no | yes | yes |
| `POST /api/v1/orders/{id}/refunds` | no | yes, with a code and a reason | yes, with a code and a reason |
| `PATCH /api/v1/orders/{id}/status` | no | only to cancel, with a code and a reason | yes, with a code and a reason |
| `PATCH /api/v1/orders/{id}/requested-time` | no | no | yes |
| Every change under `/api/v1/menu/`: add, change, reorder, restore, pictures, prices at a location | no | no | yes |
| `POST .../archive` of a menu category, item, modifier group or choice | no | no | yes, with a code and a reason |
| `GET /api/v1/operator-access` (name, role and when it ends), `POST .../step-up`, `DELETE /api/v1/operator-access` | yes | yes | yes |
| `POST /api/v1/operator-access/handover` (a code that opens the restaurant's admin, where the rows of this table still decide: support and billing find the printers there) | yes | yes | yes |
| The rest of the restaurant's admin (KAN-354): its public pages' data and billing to read; locations, hours, closures, delivery zones, announcements, catering, bookings, inquiries, emails, reviews and coupons to read and change; sales reports to read | no | no | yes |
| Website (KAN-407): branding, logo, the home page draft, pictures, a preview link and publishing | no | no | yes |
| Loyalty (KAN-407): settings, campaigns, rewards, tiers, a member's tier, and members with their points history, emails masked in the lists | no | no | yes |
| Printers (KAN-408): list and read them, print settings, add, claim with the code the printer prints, print the claim code again, test print | yes | yes | yes |
| `DELETE` of a printer; `POST .../printers/{id}/broker-login` | yes, with a code and a reason | yes, with a code and a reason | yes, with a code and a reason |
| `DELETE` of a loyalty campaign, reward or tier; `PUT` and `DELETE /api/v1/admin/locations/{id}/printer-broker` | no | no | yes, with a code and a reason |
| Exports (KAN-409): `GET /api/v1/admin/customers/export`, `/coupons/{id}/uses/export`, `/loyalty/members/export`, `/loyalty/transactions/export`, `/loyalty/redemptions/export` | no | no | yes, with a code and a reason |
| `GET`, `PATCH /api/v1/admin/customer-accounts/{userId}` (name and phone, not the email), `POST .../password-reset` (to the customer's own address), `POST /api/v1/loyalty/members/{userId}/adjustments` | no | no | yes |
| `DELETE /api/v1/admin/customer-accounts/{userId}`, `DELETE` of an announcement, delivery zone, booking block or review, and `POST /api/v1/coupons/{id}/archive` | no | no | yes, with a code and a reason |

"With a code" means an authenticator code entered within the last five minutes, otherwise 403
`STEP_UP_REQUIRED`. The reason goes in the `X-Operator-Reason` header, as one line of
percent-encoded UTF-8 of at most 300 characters; without one the answer is 400
`OPERATOR_REASON_REQUIRED` (KAN-350).

Everything else answers 403, public endpoints included, and a new endpoint stays closed to them until
it is added to `OperatorAccessRules` and to the `INSIDE_AS_` lists in `AuthorizationMatrixIT`. Left out for
every role: integration secrets (the console has its own page for them), starting or continuing Stripe
setup, where the bank account for payouts is entered, and connecting a Stripe account the restaurant
already has, which are both the owner's alone, people's passwords,
sign-in factors, roles and the locations they work at, saved cards, and a customer's sign-in email.
Also left out: asking for a design change, approving a manager's points request, and what only an
owner may agree to. A website's look, sections, HTML blocks and scripts are changed in the console.
The customer account endpoints are for operators only: the restaurant's own staff get 403 there.

A live order stream ends within 20 seconds of the operator leaving, or losing access any other way,
and sends nothing about orders after that.

An operator opens the restaurant's admin from the console (KAN-354). The console asks for a code,
which works once and for a minute, and gives it to the admin's window with `postMessage`; the admin
sends it to `POST /api/v1/auth/operator-access` and gets a token of the same access, so the admin
opens to them no more than the table says for their role: an administrator works in most of it, and
support and billing operators set up its printers (KAN-408). No token or code is ever in an address.

The access ends after an hour, and before that when the operator leaves, signs out of the console,
is disabled or gets another role, starts again at the same restaurant, or when the restaurant is
suspended or archived. It is checked on every request; after it ends the answer is 401
`OPERATOR_ACCESS_ENDED`.

The restaurant's owner reads in their audit log who was there, when and why
(`OPERATOR_ACCESS_STARTED` and `OPERATOR_ACCESS_ENDED`), each order, customer, loyalty
member, booking, inquiry or message page they opened and each export (`OPERATOR_ACCESS_VIEWED`,
written before it is shown) and each change they made or tried
(`OPERATOR_ACCESS_CHANGED`, with the reason). The console's activity log shows the same entries. An
order's history and a refund name the operator in `changedByOperator` and `requestedByOperator`.

## Archived restaurants

An archived restaurant is read-only for platform operators too: every change under
`/api/v1/platform/tenants/{id}/` answers 409 `TENANT_ARCHIVED` until an operator administrator
reactivates it. A suspended one can still be changed, so its setup can be fixed first (KAN-276).
