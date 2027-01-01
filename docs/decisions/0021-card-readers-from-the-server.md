# 21. Drive Stripe card readers at the till from the server

- **Status:** Accepted
- **Date:** 2027-01-01
- **Story:** KAN-374

## Context

Guests pay at the counter with a card. Staff typed the total into the restaurant's own machine and
recorded that at the till (KAN-429), which is slow and lets the two disagree. The product owner chose
the Stripe Reader S710. The till runs on Windows, in a browser and on Android tablets.

## Options considered

| Option | For | Against |
| --- | --- | --- |
| Server-driven: the server asks the reader through Stripe's API | Stripe recommends it for its smart readers; one way for every till; no SDK, no key and no connection token on a till | Needs the internet on both sides, so no offline payments |
| Stripe's Terminal SDK in the till | Offline payments on some readers | An SDK per platform, none for a Windows program; the till would have to finish the payment itself |
| Keep the separate machine | Nothing to build | Two systems that disagree, refunds by hand |

## Decision

The server drives the readers with the Stripe Java SDK, on each location's connected account
(ADR 0019).

- A reader payment is a row in `payments` with the provider `CARD_READER`, saved before the reader
  hears of it, and one of an order's payments at the till like cash.
- Only Stripe says that a payment ended. The till's read, the webhook and the clean-up job all record
  the PaymentIntent's state through `PaymentSettlement`, which locks the order first, so they can
  come in any order and more than once.
- Two partial unique indexes keep one open payment per order and per reader. Stripe would otherwise
  let a new payment take the place of one that waits on the same reader.
- A declined card tries the same PaymentIntent again, so a guest is charged once at most.
- Stripe keeps the readers. Here only the Terminal location's id is stored.
- No credit card surcharge at the counter: the prices are the same however a guest pays.
- No application fee at the till until KAN-378 is decided. One method in `ReaderPayments` sets it.

## Consequences

- No card payments while the internet is down. Cash and the restaurant's own machine still work, and
  an offline mode would need Stripe's SDK on the till.
- While it waits for a card, a till asks about once a second, which makes one or two calls to Stripe.
- The tests run against a stand-in that follows Stripe's documentation of its simulated reader
  (`SimulatedTerminal`). One run with a test mode key and one with a real S710 are needed before the
  first restaurant uses it.

Stripe references:
[Server-driven integration](https://docs.stripe.com/terminal/payments/setup-integration?terminal-sdk-platform=server-driven),
[Collect card payments](https://docs.stripe.com/terminal/payments/collect-card-payment?terminal-sdk-platform=server-driven),
[Terminal with Connect](https://docs.stripe.com/terminal/features/connect),
[Simulated reader](https://docs.stripe.com/terminal/references/testing).
