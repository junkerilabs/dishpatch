# Stripe Connect setup

Dishpatch takes card payments as Stripe Connect direct charges on each restaurant's connected
account (ADR 0019). This page lists the values the backend needs and where they come from. Never
paste a value into chat, an issue or a commit: put it in the environment or in GitHub's secrets.

## Values

| Environment variable | What it is | Where to find it (test mode on) | Needed by |
| --- | --- | --- | --- |
| `STRIPE_SECRET_KEY` | Platform secret key (`sk_test_...`), or a restricted key (`rk_test_...`) | Developers > API keys > Secret key | The running app; already a GitHub Actions secret |
| `STRIPE_PUBLISHABLE_KEY` | Platform publishable key (`pk_test_...`), handed to Stripe.js | Developers > API keys > Publishable key | The running app; already a GitHub Actions secret |
| `STRIPE_WEBHOOK_SECRET` | Signs events about the platform's own account (`whsec_...`) | Developers > Webhooks > the endpoint listening to "Your account" > Signing secret | The running app |
| `STRIPE_CONNECT_WEBHOOK_SECRET` | Signs events about connected accounts (`whsec_...`) | Developers > Webhooks > the endpoint listening to "Connected accounts" > Signing secret | The running app |
| `STRIPE_CONNECT_CLIENT_ID` | Connect client id (`ca_...`) | Settings > Connect > Onboarding options > OAuth | The running app, to let restaurants connect an existing Stripe account (KAN-220); empty turns that off |

The application refuses to start without the first four, with a malformed value, or with a live
key beside a test key. Tests use placeholders from `src/test/resources/config/application.yml` and
answer Stripe from a stub, so CI needs none of these to run the test suite.

## Webhook endpoints

Register two endpoints in Developers > Webhooks:

- `https://<api host>/webhooks/stripe/connect`, listening to events on connected accounts:
  `payment_intent.*`, `charge.dispute.created`, `refund.*`, `charge.refund.updated`,
  `account.updated` and `account.application.deauthorized`. The last two keep each location's
  account status current: when Stripe turns charges off or the restaurant disconnects, online card
  checkout is refused and cash ordering still works.
- `https://<api host>/webhooks/stripe/platform`, listening to events on your account
  (`application_fee.created`, `application_fee.refunded`).

Each endpoint has its own signing secret; copy each into its variable above. The app finds the
location from the connected account the event names; an event for an account no location has is
kept aside, not processed ([runbook](runbooks.md#stripe-webhook-failures-and-replays)). For local work, the
Stripe CLI can forward events: `stripe listen --forward-connect-to localhost:8080/webhooks/stripe/connect`
prints a signing secret for that session.

## Restaurants with an existing Stripe account

New restaurants use hosted onboarding. A restaurant that already has its own Stripe account can
connect it instead and keep its bank details and payout history (KAN-220):

1. In Settings > Connect > Onboarding options > OAuth, turn on OAuth for standard accounts and copy
   the client id into `STRIPE_CONNECT_CLIENT_ID`.
2. Under Redirects, add the admin app page in `STRIPE_OAUTH_REDIRECT_URL`. Stripe sends the owner
   back there with `code` and `state`, or with `error` when they decline, and the page posts them
   to `POST /api/v1/admin/locations/{locationId}/payments/connect-existing/complete`.

Each link's state works once, for the owner who asked, for 15 minutes. Only the connected account's
id is kept from Stripe's answer.

## Apple Pay and Google Pay

Nobody has to set these up. When a location connects, by either way, its storefront addresses are
registered on the Stripe account and both wallets are switched on there. An hourly job does the same
for an address added later. A wallet or an address that the owner switched off at Stripe stays off.

To switch a wallet back on, the owner uses Settings > Payment methods in their own Stripe Dashboard,
under the settings for this platform.

## Going live

Repeat the steps with test mode off and the live values. Live and test values must never be mixed.

## Collecting the card on the checkout page

Online payment is offered only while the location has it switched on and Stripe lets its account
charge (KAN-219). `GET /api/v1/locations/{locationId}` answers both questions at once:
`paymentMethods.online`, and `cardPayment`, which is there exactly when online payment is. A quote or
an order paid online is otherwise refused with `PAYMENT_METHOD_NOT_ACCEPTED`, and catering, which is
always paid online, is not offered. The owner's saved setting does not change. Browsers keep that
answer for up to a minute, like the rest of the location, so a page must still handle
`PAYMENT_METHOD_NOT_ACCEPTED`: read the location again and offer what it then accepts.

`cardPayment` lets the page show the card form before the order exists (KAN-338), as in Stripe's
[Finalize payments on the server](https://docs.stripe.com/payments/finalize-payments-on-the-server):

1. Start `Stripe(publishableKey, {stripeAccount})`. Stripe makes both values to be public.
2. Create Elements with `mode: "payment"`, the quote's `total` in the currency's smallest unit, its
   `currency` in lower case, and `allowedPaymentMethodTypes` when `cardPayment` has it. Leave out
   `captureMethod` and `setupFutureUsage`: the payment is created without them, and the two must
   agree. A total of zero needs no card.
3. Call `elements.update({amount})` whenever the quote changes, since wallets show the amount.
4. When the customer pays, call `elements.submit()`, then `stripe.createConfirmationToken` with a
   `return_url`, which Stripe requires for payment methods that leave the page.
5. Place the order. What is charged is always the order's `totals.total`. If it is not the amount the
   customer saw, show it and make a new token when they agree to it.
6. Send the token to `POST /api/v1/orders/lookup/{guestToken}/payment/confirmation`, or
   `POST /api/v1/orders/{orderId}/payment/confirmation` for a signed-in customer. This creates and
   confirms the payment.
7. On `REQUIRES_ACTION`, call `stripe.handleNextAction({clientSecret})`. On `PAYMENT_CARD_REFUSED`,
   make a new token and repeat step 6 for the same order.

## Card readers at the till

A till charges cards on Stripe's smart readers, such as the S710 (KAN-374,
[ADR 0021](../decisions/0021-card-readers-from-the-server.md)). The server asks the reader through
Stripe, so the till needs no Stripe key and the reader needs only the internet.

1. The location's Stripe account must be able to take charges, and the reader is bought for that
   account or a platform that it belongs to.
2. On the reader, open Settings with the PIN Stripe gives, and choose **Generate pairing code**.
3. A manager enters the code on the till, or in `POST /api/v1/locations/{id}/card-readers`. The first
   reader also makes the location's place at Stripe Terminal, with its name, its address and the tips
   that readers suggest (15, 20 and 25 percent). Both can be changed in the location's Stripe
   Dashboard, under Terminal.

No webhook is added: the payment and charge events of the Connect endpoint above bring the news.

Receipts, printed and by email, name the card with its last four digits and the chip's application
with its id (AID), which the card networks require.

To try it without a reader, use a test mode key and a test account that may take charges, and pair
with the registration code `simulated-s710`. Hold a test card to it with Stripe's command line:
`stripe terminal readers test_helpers present_payment_method tmr_... --stripe-account acct_...`, or
another card with `-d "card_present[number]=4000000000000002" -d type=card_present` for a declined one.

## Saved cards

A signed-in customer with a confirmed email can save cards and pay with them (KAN-113). There is
nothing to turn on. Payments are direct charges, so Stripe keeps the customer and the cards on the
restaurant's own account: a card saved at one location is not offered at another. Dishpatch stores
only Stripe's customer id, in `payment_customers`. The Stripe customer has no name or email.

- **At checkout:** call `POST /api/v1/locations/{locationId}/saved-cards/session` and give Elements
  its `customerSessionClientSecret`, beside the options above. Stripe's form then shows the saved
  cards and a box to save a new one. Nothing else changes: make the confirmation token and send it as
  before. If the call fails, leave the option out and the form still takes a new card. Ask again
  after `expiresAt`.
- **On the account page:** `GET .../saved-cards` lists brand, last four digits and expiry, read from
  Stripe each time. `DELETE .../saved-cards/{cardId}` removes one. To add one without an order, call
  `POST .../saved-cards/setup`, create Elements with its `clientSecret`, and call
  `stripe.confirmSetup` with `payment_method_data: {allow_redisplay: "always"}`, or checkout will not
  offer the card.
- Cards are saved for the customer's own later orders (`on_session`). Nothing charges them while the
  customer is away, and staff who take a payment for a customer can't use them.
- If a restaurant deletes the customer in its Stripe Dashboard, the next session makes a new one, and
  the cards are gone.
- When a customer's data is erased, the `saved-card-removal` task deletes their Stripe customers, and
  the cards with them. On an account that disconnected from Dishpatch it can't, and the log says
  which customer stays there. That customer has no name or email.

## Credit card surcharge (fee-payer option 3)

Option 3 is "customer pays service fee + credit card surcharge" (KAN-238). The customer pays the
Dishpatch service fee and, on credit cards only, a separate "Credit card surcharge (X%)" line. It
follows the rules Toast and Clover apply to their restaurants (checked Dec 21, 2026).

- **Switch:** `FEES_CREDIT_CARD_SURCHARGE_ENABLED` (off by default) lets operators choose option 3
  at all.
- **Rate:** the lowest of the location's processing rate, the card networks' cap, the state's cap
  and the restaurant's documented cost of acceptance. Applied to the food subtotal after discounts,
  without tax, tip, delivery or the service fee, rounded half up to the cent.
- **Cards:** credit only. Debit, prepaid and unknown cards pay no surcharge, so the restaurant covers
  the whole processing fee on them.
- **How the card is charged (KAN-330):** the surcharge depends on the card, so only the server
  confirms the payment of such an order: its PaymentIntent has `confirmation_method=manual` and
  takes cards only. The client sends the confirmation token to
  `POST /api/v1/orders/{orderId}/payment/confirmation`. When the answer is `REQUIRES_ACTION`, it lets
  Stripe.js run the bank's check, then calls the same endpoint again with the same token, which
  charges the card. A new token means the customer entered another card, which is priced again.
  Orders that can't be surcharged work as before.
- **Rules in configuration** (`dishpatch.location.fees.surcharge` in `application.yml`):
  `network-cap` (0.03), `blocked-regions` (CT, ME, MA, CO, KS, NY, PR) and `region-caps` (OK:
  0.02). Change them there when a rule changes.
- **Before an operator can set it:** the location's state must allow surcharging, the operator
  records the date the processor and card-network notice or registration was completed (at least 30
  days before surcharging, as Stripe advises), and the owner acknowledges the gap on
  `POST /api/v1/locations/{locationId}/fees/surcharge-acknowledgement`. The fee settings show the gap
  on a $40.00 order paid by credit and by debit card.
- **Moving state:** a location on option 3 whose state stops allowing surcharging is treated as
  option 2 for new orders (`effectiveFeePayer`).
