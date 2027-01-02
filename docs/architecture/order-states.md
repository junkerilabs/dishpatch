# Order states

An order's status changes only through `OrderStatuses` (KAN-98), which checks the rules in
`OrderTransitions`, the caller's `If-Match` version and who is asking, then writes the status
history and publishes `OrderStatusChanged` in the same transaction. The golden scenarios in
`src/test/resources/scenarios/order-states` pin every pair below.

Staff move an order with `PATCH /api/v1/orders/{orderId}/status`, sending `{"status": ...,
"reason": ...}` (the reason is optional and kept in the history) and the `ETag` from
`GET /api/v1/orders/{orderId}` in `If-Match` (KAN-296). An order at a location the caller doesn't
work at answers 404.

Staff may skip steps forward but never move back, never use another fulfillment type's statuses
and never leave a final status. Every non-final status can be cancelled.

## Taking a wrong tap back

`POST /api/v1/orders/{orderId}/status/undo` takes back the last move of an order that was made ready,
sent out or handed over by mistake. The server reads in the history what the order was before, so a
caller never names a status, and a repeat undoes the step before that one.

- It reaches back 24 hours and no further than `CONFIRMED`. A cancelled order stays cancelled: its
  money, its coupon and its points went back.
- Nobody is emailed and nothing prints. `OrderStatusChanged` says that it is `undone`, and the
  history keeps both moves. When the order is ready again, the customer is told again.
- An order that is being made again is back on expo's screen, and on those of the stations that had
  not finished it.
- A payment that a till or a card took stays. Where the handover was the only record of it (KAN-403),
  the order is unpaid again, so a manager or an owner takes that back
  (`ORDER_UNDO_NEEDS_MANAGER`). Points earned at the handover stay until the order is cancelled, and
  are not given twice.
- An order that was handed over once may be food that the guest has. Cancelling it after the handover
  was taken back gives all its money back, so that takes a manager or an owner
  (`ORDER_CANCEL_NEEDS_MANAGER`) and a reason (`ORDER_CANCEL_NEEDS_REASON`), and the audit log says
  `ORDER_CANCELLED_AFTER_HANDOVER`. Its customer can't cancel it any more.

## Orders for a later time

A scheduled order (KAN-298) keeps two times: `requestedTime`, when the customer wants it, and
`kitchenAt`, that time minus the location's preparation time (KAN-301).

- Its ticket is one print task planned for `kitchenAt`, whether the location prints on placement or
  on acceptance. The rule that expires stale prints (KAN-286) counts from the planned time. A ticket
  is skipped when its order was cancelled.
- `GET /api/v1/orders/upcoming` lists the scheduled orders that are pending or confirmed, the one
  wanted soonest first.
- Moving one to `PREPARING` sends it to the kitchen early: `kitchenAt` becomes now and the ticket
  prints.
- `PATCH /api/v1/orders/{orderId}/requested-time` moves one to another time the location offers,
  while it is pending or confirmed. The planned ticket moves with it, and the customer is emailed. A
  ticket that already printed doesn't print again by itself; staff reprint it.
- The customer gets a reminder 24 hours before when the order was placed more than 48 hours ahead.
- The abandoned-order job treats a scheduled order like any other, except that a recovered payment
  moves it to `CONFIRMED` instead of `PREPARING` while its `kitchenAt` is still ahead.
- An unpaid online order that keeps something from others, a catering place or a use of a coupon, is
  abandoned after 30 minutes instead of 12 hours (KAN-329).

## Courses that wait

An order at a table can hold dishes back until staff send their course (KAN-486). A held line has
`held: true` and is not the kitchen's yet: it is under `waitingLines` on the ticket and prints nothing.

- `POST /api/v1/orders/{orderId}/course-sends` sends a whole course. It can't be taken back, and a
  second press is refused (`ORDER_COURSE_NOT_HELD`), so two tills send it once.
- An order with a held course can't be made ready or served (`ORDER_COURSE_HELD`). When expo bumps
  what the kitchen has, the order stays `PREPARING` and comes back with its next course.
- A ticket whose course was sent queues from that moment and not from when the order was placed.
- Left-out fields of a change stay as they were. Seat 0 stands for the whole table.

## Orders made somewhere else

A paired program sends the orders that a restaurant gets in a marketplace, on another website or on
another till (KAN-436). `ExternalOrders` keeps one copy of each, by its location, channel and id
there, however often and by whichever program it is sent.

- A new one starts `CONFIRMED`: whoever sold it has promised it already. It keeps the prices, tax
  and total of that place and has the payment method `ELSEWHERE`. Nothing here charges it, refunds
  it, takes a fee on it or takes its payment at a till.
- The program sends the whole order again when it changes there, with a higher revision. The kitchen
  sees what is different as it does when staff change an order; money, a payment, a name or a label
  alone is no news for it. An older or equal revision changes nothing.
- An id that names an order made more than a day earlier or later is another order's: that till
  counts from the start again. The program is refused with `EXTERNAL_ID_REUSED`, and the order that
  is here stays as it is.
- One that is cancelled there is cancelled here, unless it was handed over. One that was cancelled
  here stays so. One that was cancelled before it ever came leaves no copy.
- It may bring the guest's phone number and address (`guestPhone`, `guestAddress`) where that place
  gives them. Only staff read them, and nobody here is sent there.
- The orders of another till (`OTHER_TILL`) don't print by themselves, because that till printed
  them. The others print as the location's own.

### Our orders in a till that is not ours

A restaurant may ring every order up on another till as well, for a while or for good. A program
beside that till, paired as `TILL_LINK`, puts ours into it (KAN-439). It asks
`GET /locations/{id}/other-till-orders` for those that still have to go in, and reports each:

| Report | What happens |
| --- | --- |
| `IN` | Done. The order comes again only when it changes here, so that the program can follow. |
| `FAILED`, `HELD` | It waits for a person, with the reason. |
| `FOLLOW_UP` | It is in, and a person has something left to do there, such as voiding it. |

An order that nobody put in within an hour waits for a person too, because somebody may have rung it
in by then. The person answers `SEND`, and the program gets it again, or `RANG_IN`, and it never
comes back. If the program put it in at the same moment, the order waits once more, to have one of
the two voided. Only orders from after the pairing count; a program paired again within a day goes
on where the one before it stopped.

Both programs, this one and the one that reads order emails, check in every minute
(`POST /device/check-ins`, KAN-440). After five minutes of silence or trouble while the location is
open, `GET /locations/{id}/program-warnings` lists the program for the screens, and each owner gets
one email. The warning ends with the next good check-in.

### Orders that come by email

The program that reads a location's order emails, paired as `ORDER_READER`, asks
`GET /locations/{id}/email-order-sources` before each round what to do with each place they come
from (KAN-444): nothing (`OFF`, where nobody chose), only list them (`LIST_ONLY`), or send them in
(`LIVE`). A manager or an owner chooses in the admin. The backend takes no new order from that
program for a place that isn't live, whatever the program thinks, and keeps those it has.

Once a day it holds what it read beside the orders that came in, whoever sent them, with
`POST /locations/{id}/email-order-comparisons` (KAN-443). The answer names the orders that are in an
email and not here, those that are here and in no email, and those with other dishes or another
total. So a week of only listing shows whether the emails bring what the program beside the other
till brings. Nothing is kept or changed by it.

## In the kitchen

A kitchen screen works through tickets (KAN-370), which `KitchenTickets` keeps beside the order in
`kitchen_tickets`, `kitchen_bumps` and `kitchen_done_lines`. The golden scenarios in
`src/test/resources/scenarios/kitchen` pin these rules.

- Any screen starts an order (KAN-383), which moves a confirmed one to `PREPARING` through
  `OrderStatuses`; one for a later time starts now, but not more than 4 hours before its
  `kitchenAt`, because a start can't be taken back. Starting is optional, and starting an order that
  is past that changes nothing.
- A cook marks a line done or not done. A station bumps its part of an order when it is finished,
  which takes the ticket off that station's screen only. When every station on the order has bumped,
  the ticket says so; a dish that no station makes is for expo and does not hold it up.
- Expo's bump takes the ticket off every screen and moves a confirmed or preparing order to
  `READY`, or `READY_FOR_PICKUP` for a pickup order, through `OrderStatuses`. The history names the
  person, or says that a kitchen screen did it. An order for a later time has the same limit as a
  start: not more than 4 hours before its `kitchenAt`, because the customer is told that it is
  ready. That holds too for one that was started and then moved to a later time at a till. For food
  made further ahead, such as catering, staff first move the order to `PREPARING`, or make it ready,
  from the order itself, which has no such limit.
- A station recalls a ticket to its own screen, and expo to every screen. The lines a cook marked
  stay marked. An order that was ready is then being made again, so the till doesn't call it ready
  while the kitchen cooks. One that was sent out or handed over keeps its status.
- A pending order is not in the kitchen. One for a later time shows from its `kitchenAt`. One
  cancelled after the kitchen may have started it stays, marked `CANCELLED`, until it is bumped.
- Any screen puts a ticket above the others on every screen, or back in its place (KAN-451). It
  stays first until then, also when it is recalled, and nothing tells the customer.
- A screen prints a ticket on the kitchen's printers, whole or its station's part, once for each
  press (KAN-451).
- Two hours after the location closes, the orders that nobody finished leave the screens, so the
  kitchen starts the next day with an empty board (KAN-441). Those that came in the first hour after
  closing go with them. Nothing happens to the orders themselves, and one for later comes at its
  time. Where a location never closes, screens look back 24 hours.
- Each change locks the order's `kitchen_tickets` row first, so two screens take turns, and goes out
  on the location's live stream as `KITCHEN`.

On paper the stations work the same way (KAN-389). `StationTickets` divides an order's kitchen
ticket among the location's kitchen printers:

- A printer without stations prints whole orders. That is every printer until a manager gives one
  stations, and it is how expo's printer stays set.
- A printer with stations prints only what they make, and nothing for an order they make nothing of.
- Every dish is on some ticket. While no kitchen printer prints whole orders, every one of them adds
  the dishes that would be on none: those of a station without a printer, under `NO PRINTER` with
  its name, and those that no station makes, under `NO STATION`. The log warns of the first.
- A station the restaurant removes counts for nothing: a printer that had only that one prints
  whole orders again.
- A reprint of one station follows the same rules, with that station's dishes alone.
- When staff change an order, the ticket of each station marks its own new and changed dishes and
  lists what came off under `DO NOT MAKE`, also when nothing else is left for that station. A
  station whose dishes stayed the same reads `SAME DISHES AS BEFORE`.

## Accepting orders automatically

Each location has an `autoAcceptOrders` setting (KAN-306), on by default and changed with the rest
of the location's details (`PUT /api/v1/admin/locations/{locationId}`). When it is on, the system
moves a new order from `PENDING` to `CONFIRMED` through `OrderStatuses`, as a staff accept does, so
the history (with no user), `OrderStatusChanged`, the customer's email and printing all follow:

- A cash order is accepted in the transaction that places it, after everything else in checkout
  succeeded.
- A cash order that is larger than usual (`dishpatch.checkout.unpaid-auto-accept-max-total` and
  `-max-units`, 300 in the location's currency and 50 units) is not accepted by itself: it waits
  as `PENDING` until staff accept it.
- A card order is accepted at the end of the transaction that records its payment. A payment that
  failed, does not match the order or arrives after a cancel accepts nothing (BR-023), and a
  repeated report finds the order already moved.

An order keeps the setting it was placed with, so a change affects new orders only. An order that
moved first, such as one the abandoned-order job recovers straight to `PREPARING` (KAN-108), is left
as it is. When the setting is off, orders wait for staff.

## Cash orders

An order paid in person (`CASH_ON_PICKUP`, `CASH_ON_DELIVERY`) is unpaid until it is handed over:
moving it to `PICKED_UP`, `DELIVERED` or `SERVED` also records its payment (KAN-403), in the same change and
with one new version. The API then shows `payment` as `PAID` instead of `CASH_DUE`; its
`paymentMethod` still says it was cash, so no card refund is offered for it. No payment email or
`OrderPaid` event goes out, since the restaurant took the money itself. A cancelled cash order stays
unpaid.

## Cash at a till

Someone who entered their PIN on a paired till takes cash for an order there (KAN-375):
`POST /api/v1/orders/{orderId}/cash-payments` with what the guest gave. It works for an order that
staff took and for a website order to be paid at the restaurant, before or after the kitchen makes
it, and not for an online order, whose customer may be paying by card at the same moment.

- The cash belongs to the till's open drawer session. With no session open it is refused
  (`DRAWER_NOT_OPEN`).
- The order becomes `PAID` and its `paymentMethod` becomes `CASH_AT_TILL`, how it was really paid.
  Its status does not move, and it still earns loyalty points at the handover.
- An order is paid once. The drawer session is locked first, and the payment's attempt number is
  unique for the order, so of two tills at the same moment one gets `ORDER_ALREADY_PAID`.
- `GET /api/v1/orders?unpaid=true` lists the orders still to be paid at the restaurant.
- An order that was taken at a till, or that is handed over at one, has to be paid first
  (`ORDER_NOT_PAID`). So has every order paid in person at a location whose staff take orders on a
  till, whoever hands it over and wherever: its money belongs in that till's drawer. Where there is no
  till, staff record the payment by handing the order over.
- A manager or an owner gives cash back with `POST .../cash-refunds`, up to the same limit as a card
  refund. It settles at once, against the drawer it came out of. A paid order can be cancelled only
  once all its cash went back (`ORDER_CASH_NOT_RETURNED`).
- Staff see each payment and refund in the order's `tenders`: the amount, what was given, the
  change, the person, the till and the drawer session.

### Cards on the restaurant's own machine

`POST /api/v1/orders/{orderId}/card-machine-payments` records at a till that staff charged the total
on the restaurant's own card machine, with the slip's number or the card's last four digits if they
like. No money moves here and no card number comes in. The order becomes `PAID` with the
`paymentMethod` `CARD_AT_TILL` and goes on as after cash, but no drawer is needed or changed. What a
manager or an owner gives back on that machine is recorded with `POST .../card-machine-refunds`, by
the same rules as cash.

### Cards on a reader at the till

`POST /api/v1/orders/{orderId}/reader-payments` asks a guest for their card on a Stripe reader at the
counter (KAN-374, [ADR 0021](../decisions/0021-card-readers-from-the-server.md)), for the whole order
or a part of it. The till reads the payment every second or two and shows its `state`:

| State | Meaning | What staff can do |
| --- | --- | --- |
| `WAITING` | the reader asks for the card, or charges it | cancel |
| `APPROVED` | the card was charged and the order, or the part, is paid | |
| `DECLINED` | the bank said no; `message` says why | ask again with another card, cancel |
| `GUEST_CANCELLED` | the guest pressed cancel on the reader | ask again, cancel |
| `READER_OFFLINE` | Stripe does not hear from the reader | wait, cancel |
| `NOT_ON_READER` | the reader shows something else, such as after a restart | ask again, cancel |
| `CANCELLED` | it ended and nothing was charged | pay another way |

- The order becomes `PAID` with the `paymentMethod` `CARD_AT_TILL`, or `SPLIT`, when Stripe says that
  the card was charged: through its event or the till's next read, whichever comes first. The tip that
  the guest picked on the reader is added to the order then.
- An order waits for one card at a time and takes no other payment meanwhile (`PAYMENT_IN_PROGRESS`).
  A reader takes one payment at a time (`CARD_READER_BUSY`).
- Asking again is the same payment at Stripe, so it is charged once. A till that got no answer sends
  the same `Idempotency-Key` again and finds its payment.
- A payment that nobody finished is ended after 15 minutes (`dishpatch.reader-payments`).
- An order that is cancelled while the reader asks ends the payment. A card that was charged at that
  moment gets all of it back.
- When staff change the order while the reader asks, the order has the difference to give back or to
  take, as after any other payment.
- Money goes back to the card with `POST .../card-reader-refunds`, through Stripe, up to the same
  limit as any refund. The difference after an order came to less goes back the same way. When the
  bank refuses it, the order still has it to give back and the payment is flagged for staff.
- A credit card costs the guest no more than cash, and Dishpatch takes no fee of it yet (KAN-378).

### Orders paid to a delivery service

A guest who ordered on Grubhub, DoorDash or Uber Eats paid there (KAN-460).
`POST /api/v1/orders/{orderId}/delivery-service-payments` records that at a till, with the service's
own order number if staff like. The order becomes `PAID` with the `paymentMethod` `GRUBHUB`,
`DOORDASH` or `UBER_EATS`, and no drawer is needed or changed. The service pays the restaurant itself,
so what it gave back to the guest is only recorded, with `POST .../delivery-service-refunds`, by the
same rules as cash. The order earns no loyalty points. The sales report has a line for each service,
and its `deliveryServiceTax` is the part of the sales tax on these orders: in most states the service
collects that tax and pays it itself.

A location's tills have a button for a service once a manager switches it on, in `services` of
`PUT /api/v1/locations/{locationId}/custom-tenders`. None is on at first. The switch only changes the
buttons: a payment is recorded whether its service is on or off, because a till may not have read the
change yet. Orders that come in from a service by themselves don't depend on it.

### The restaurant's own ways to pay

A location's managers add their own ways to pay with `PUT /api/v1/locations/{locationId}/custom-tenders`,
such as a local delivery service or a house gift voucher (KAN-461). A till shows a button for each
shown one. `POST /api/v1/orders/{orderId}/custom-tender-payments` records that the total was paid with
one, with such as the voucher's number if staff like. The order becomes `PAID` with the
`paymentMethod` `CUSTOM_TENDER`, and `customTenderName` keeps the name it had then. Nothing is charged
and no drawer is needed or changed. What a manager or an owner gave back that way is recorded with
`POST .../custom-tender-refunds`, by the same rules as cash. The order earns loyalty points and its tax
counts like any other. The sales report lists each by its newest name in `customTenders`. One is never
deleted, only hidden, because past orders name it.

### Changing an order

An order that staff took can be changed until it is paid, also while the kitchen makes it:
`PUT /api/v1/orders/{orderId}/staff-order` with `If-Match` and the whole order as it is to be. Its
status does not move.

- A line named by its `lineId` stays, at the price it had, with another quantity or note if asked.
  A line left out comes off. A new one costs what the menu says now, or what staff type for a custom
  item.
- Tax and a staff discount are worked out again. An amount off stays, up to all of the food.
- When staff make the change, the discount comes to no more than they may give without a manager for
  the order as it is now, or than it was before when that took a manager. The change itself always
  goes through. The answer's `staffDiscount.limitedFrom` then says what the discount would have come
  to, and staff can give it again with an approval. A manager's or an owner's change has no such
  limit.
- A line that comes off keeps its row, marked `REMOVED`. It counts nowhere and shows only in the
  order's `removedLines` and on the kitchen's ticket, until the next change.
- Taking off a dish that the kitchen has needs a reason, and a manager where the owner wants one
  (KAN-508). A till before 0.6.0 can't ask, so there the dish comes off and the day's report says
  that no reason was given. A till says with `canAskWhy` that it asks, and is held to that from
  then on.
- Dishes that are new or changed go back on their stations' screens, not done, also when the
  kitchen had finished the order. Where orders print by themselves, a kitchen ticket prints that
  names what changed.
- The audit log records who changed what, and the total before and after
  (`ORDER_CHANGED_AT_TILL`).

### Discounts by staff

Staff take a percent or an amount off an order they took, with a reason, until it is paid
(KAN-376): `PUT /api/v1/orders/{orderId}/staff-discount`, and `DELETE` to take it back.

- It comes off the food and drink after any coupon and reward, so tax is charged on what is left.
- An order has one. A new one replaces it, so small steps never add up past the limit.
- The owner sets the most that staff give without a manager, as a percent of the food and drink. It
  starts at zero. Above it staff get `DISCOUNT_NEEDS_MANAGER` and need a `DISCOUNT` approval for
  that order and the money it takes off. The audit log names both people.
- A paid or cancelled order and an order from the website take none (`DISCOUNT_NOT_ALLOWED`).

### Counting the drawer

A drawer session runs from the cash put in a till's drawer until it is counted (KAN-377). In
between, `POST .../drawer-sessions/current/movements` records cash put in or taken out without a
sale and the drawer opened for neither, each with a reason.

- Expected cash is the opening float, plus cash sales, less cash refunds, plus what was paid in,
  less what was paid out. No more can be paid out than that.
- `POST .../drawer-sessions/{sessionId}/close` takes the cash counted. What the session came to is
  kept with it, so archiving its orders later changes nothing: expected, counted, sales and refunds
  by tender, cash in and out, and the discounts and cancelled orders of the orders taken at the
  till.
- Paying out, opening for no sale and closing need a manager or an owner, at the till or through an
  approval: `CASH_DRAWER` for the amount paid out, or without one for no sale, and `CLOSE_DRAWER`
  for the amount counted. The audit log names both people.
- Staff count without being told what is expected. Managers, owners and whoever closed the session
  read the report, and print it on the location's receipt printers.
- A manager says which till's drawer is plugged into a cloud printer with
  `PUT .../printers/{printerId}/drawer`. That printer opens it when it is opened with a float, and
  whenever cash goes in or out. It is not tried again after 30 seconds.
- `POST .../drawer-sessions/{sessionId}/reopen` opens the till's last session again after a mistake, as
  long as no newer one was opened there (`DRAWER_NOT_LAST`, KAN-498). It takes a reason, and a manager
  or an approval. The session goes on as if it was never closed and is counted once more. The report
  keeps each earlier count with its time, names and reason in `earlierCounts`.

## Delivery

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> CONFIRMED
    PENDING --> PREPARING
    PENDING --> READY
    PENDING --> OUT_FOR_DELIVERY
    CONFIRMED --> PREPARING
    CONFIRMED --> READY
    CONFIRMED --> OUT_FOR_DELIVERY
    CONFIRMED --> DELIVERED
    PREPARING --> READY
    PREPARING --> OUT_FOR_DELIVERY
    PREPARING --> DELIVERED
    READY --> OUT_FOR_DELIVERY
    READY --> DELIVERED
    OUT_FOR_DELIVERY --> DELIVERED
    PENDING --> CANCELLED
    CONFIRMED --> CANCELLED
    PREPARING --> CANCELLED
    READY --> CANCELLED
    OUT_FOR_DELIVERY --> CANCELLED
    DELIVERED --> [*]
    CANCELLED --> [*]
```

A pending delivery order cannot go straight to delivered; the location accepts it first.

An order that a DoorDash driver delivers moves to `OUT_FOR_DELIVERY` and `DELIVERED` by itself, by
the same rules and with no user in its history (KAN-151, [DoorDash](../operations/doordash.md)).

## Pickup

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> CONFIRMED
    PENDING --> PREPARING
    PENDING --> READY_FOR_PICKUP
    PENDING --> PICKED_UP
    CONFIRMED --> PREPARING
    CONFIRMED --> READY_FOR_PICKUP
    CONFIRMED --> PICKED_UP
    PREPARING --> READY_FOR_PICKUP
    PREPARING --> PICKED_UP
    READY_FOR_PICKUP --> PICKED_UP
    PENDING --> CANCELLED
    CONFIRMED --> CANCELLED
    PREPARING --> CANCELLED
    READY_FOR_PICKUP --> CANCELLED
    PICKED_UP --> [*]
    CANCELLED --> [*]
```

## For here

An order to eat in (`FOR_HERE`, KAN-366). Only staff take one: the website's cart check, quote and
checkout refuse it with `FOR_HERE_NOT_OFFERED`. It costs what a pickup order costs and prepares as
long. It may carry a `label`, such as a table number, which prints beside "FOR HERE" on the kitchen
ticket.

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> CONFIRMED
    PENDING --> PREPARING
    PENDING --> READY
    PENDING --> SERVED
    CONFIRMED --> PREPARING
    CONFIRMED --> READY
    CONFIRMED --> SERVED
    PREPARING --> READY
    PREPARING --> SERVED
    READY --> SERVED
    PENDING --> CANCELLED
    CONFIRMED --> CANCELLED
    PREPARING --> CANCELLED
    READY --> CANCELLED
    SERVED --> [*]
    CANCELLED --> [*]
```

## Guards

| Who | Rule |
|---|---|
| Staff and managers | Only at the locations they work at (BR-007); an order elsewhere reads as not found. |
| Staff | Can't cancel an order that holds a card payment, because the cancel refunds it in full. A manager or an owner does it (KAN-167). |
| Orders taken at a till | A manager or an owner cancels them, or approves it, since the till's drawer answers for them (KAN-376). |
| Owners | Every location. |
| Customers | Cancel their own order while it is pending or confirmed; after that the restaurant decides. |
| System | Accepting orders automatically (KAN-306), and jobs such as the abandoned-order job (KAN-108), in the caller's transaction. |
| Online orders | While the payment is pending or failed, the order can only wait or be cancelled (BR-023). |

Recording a payment sets the payment status to paid; a repeat changes nothing, and a refunded
order cannot take a new payment.

## Versions and races

Each change needs the order's current `ETag` in `If-Match`: an older one gets 412, a missing one
428 (ADR 0012). Two requests that read the same version cannot both win: the second to commit fails
the version check and gets 409.

## Catering orders

A catering order (KAN-304) moves through the same states as any order for a later time. It is held
to the location's catering menu, hours, notice, amounts and quantities instead of the everyday ones,
and it is paid online in full when it is placed.

`orders.catering_date` holds the date it is for, in the location's time zone. The daily limit counts
the orders with that date that are not cancelled, while holding a lock on the location's catering
settings, so two orders for the last place wait for each other and a cancelled order gives its place
back by itself. An order waiting for its card payment keeps its place until it is paid or cancelled.
