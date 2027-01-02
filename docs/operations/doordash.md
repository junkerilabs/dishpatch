# DoorDash deliveries

A location can send its paid delivery orders out with DoorDash Drive drivers, on its own DoorDash
account (KAN-145, KAN-149 to KAN-151). Nothing changes for a location that has not turned it on:
the restaurant delivers those orders itself. No setting on the server is needed.

**Proven only against a stub.** Dishpatch has no DoorDash account, so the tests follow DoorDash's
[public API reference](https://developer.doordash.com/en-US/api/drive/). Try a first delivery with
sandbox keys and DoorDash's delivery simulator before a restaurant relies on it.

## Connect a location

The restaurant does this with its own DoorDash account.

1. In DoorDash's [Developer Portal](https://developer.doordash.com/portal), create an access key.
   A new account gets sandbox keys only; DoorDash gives production keys after it has reviewed the
   integration.
2. Make up a long random value, for example with `openssl rand -hex 32`. DoorDash does not sign its
   webhooks; it sends this value back in each one's `Authorization` header instead.
3. In the portal's webhook settings, enter `https://<api-domain>/webhooks/doordash/<location id>`
   and choose basic authentication with that value. DoorDash keeps one address per environment for
   an account, so two locations on one account cannot both follow their deliveries.
4. Save the developer id, key id, signing secret and that value in the location's integrations, as
   the owner (`PUT /api/v1/admin/locations/{id}/integrations/DOORDASH`) or as an operator
   administrator. Secrets are encrypted and only read back masked.
5. Test the connection, then turn it on.

## What happens to an order

- When the restaurant accepts a paid delivery order, the task `delivery-dispatch` books a driver
  for when the food is ready. A later order is booked when the kitchen starts it. Cash orders are
  never booked.
- The driver gets the whole tip, or what refunds made before the booking left of it. A refund of an
  amount counts as the food's first, so the tip only shrinks when less than the tip is left of the
  order. A tip refunded after the booking is not taken back from the driver. A refund that Stripe
  has not settled yet does not count.
- DoorDash charges its fee and the tip to the restaurant's DoorDash account; the delivery fee the
  customer paid stays the location's own. Both amounts are kept on the delivery as DoorDash last
  reported them (`fee`, `tip`), and staff see them on the order. Any tax on the fee is only on
  DoorDash's invoice, which also decides what a cancelled delivery costs.
- When the fee is more than `DELIVERY_FEE_ALERT_MARGIN` (5.00) above what the customer paid for
  delivery, staff read that in the delivery's `problem` until it is over. The driver is booked all
  the same, so food never waits for an answer. The fee is the one in the booking's answer, not a
  quote: a quote has to be accepted within five minutes, and DoorDash does not document how to book
  its id after that.
- A guest's phone number goes to the driver. Signed-in customers have given none, so the driver gets
  the restaurant's.
- Each webhook makes the task `delivery-refresh` ask DoorDash where the delivery stands. A picked-up
  delivery moves the order to `OUT_FOR_DELIVERY`, a delivered one to `DELIVERED`. If DoorDash calls
  a delivery off, the order stays where it is and staff read why.
- Cancelling the order makes the task `delivery-cancel` cancel the delivery. DoorDash allows that
  only until a driver is assigned; after that its support has to do it, and staff read the reference
  to quote. A booking whose answer never came is cancelled too, in case DoorDash made it.
- A full refund alone calls no driver off: the food may still go out. Cancel the order for that. An
  order refunded in full before its driver is booked gets none.

Staff see all of this in the order's `delivery`; customers see its status, times and tracking page.

## When something goes wrong

| What staff read or you see | What to do |
|---|---|
| "DoorDash did not answer, so this delivery may or may not be booked" | Look for the order in the DoorDash portal before sending another driver. |
| "DoorDash charges … for this delivery, and the guest paid …" | The driver comes anyway. If it happens often, raise the delivery zone's fee, or the margin. |
| "A driver already has this delivery" | Call DoorDash's support with the reference. The task keeps trying meanwhile. |
| "did not accept this location's access key" | Test the connection; the key was removed or replaced. If the order was cancelled, cancel its delivery in the DoorDash portal. |
| Orders stay at `READY` though the driver has them | Webhooks are missing. Compare the address and value in the portal with the location's; `DELIVERY_WEBHOOK_REFUSED` answers mean the value differs. Staff can move the order themselves. |
| A kept `delivery-*` task | See [failed side-effect tasks](jobs.md#failed-side-effect-tasks). |
