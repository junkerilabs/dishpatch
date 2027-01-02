# 17. One pricing calculator that rounds tax once, half up, and adds the total from rounded parts

- **Status:** Accepted
- **Date:** 2026-12-19
- **Story:** KAN-93

## Context

The legacy backend works out money in several services, with tax left unrounded until the database
column rounds it and the total added up from the unrounded tax, so the saved parts of an order can
be a cent away from its saved total (BR-013). Checkout quotes, saved orders and refunds need one
set of rules so they always agree. The product owner decided the open money rules on 2026-12-19 in
the [business-rules decision log](../verification/business-rules-log.md): tax rounds once, half up
(BR-013); tax is charged on the subtotal less the store's own coupon (BR-017); prices never include
tax (BR-018); a tip with more than two decimals is refused (BR-019); percentage coupons round down
(BR-011, applied by the coupon module before pricing).

## Decision

The `pricing` module holds the only calculator, `OrderPricing`, a stateless, pure component over
the `Money` value type. Its rules:

1. **Lines.** A line total is the item price plus its chosen modifiers' prices, times the
   quantity. Prices are whole cents and quantities whole numbers, so no rounding happens.
2. **Discount.** The coupon module works out the discount (BR-011 rounds percentages down) and
   passes it in. It can never be more than the subtotal. What staff take off an order they took
   (KAN-376) comes after the coupon and loyalty reward: a percent of what they leave, rounded
   down the same way, or an amount, and never more than is left. The two together are the order's
   discount.

   What comes off by itself (KAN-519) comes first and lies on the lines, as what staff take off one
   dish does. `AutomaticDiscountRules` in the coupon module works it out from the order's lines
   alone: one dish gets one such discount, one on the whole order joins no other, and of all that
   fits the guest gets what saves the most together. A coupon comes in place of it and only when it
   saves more. Loyalty and staff's discount on the order take from what it leaves. An order that
   staff change is worked out again with the terms of when its dishes were ordered.
3. **Tax.** Tax is `(subtotal - discount) * taxRate`, rounded once to the currency's cents,
   `HALF_UP`. The service fee, delivery fee and tip are not taxed, and the discount never
   reduces them. Prices are always before tax.
4. **Total.** The total is the subtotal less the discount plus tax, service fee, delivery fee and
   tip, added up from those rounded parts. Orders store the parts (`PriceBreakdown`), and the
   total is always derived from them, so the parts, the total and the card charge agree.
5. **Line shares.** The order's discount and tax are split across lines by `MoneyShares`: each
   line's share is the rounded share of the running total up to that line less the rounded share
   before it, rounding `HALF_UP`. The shares add up exactly to the order's discount and tax, and
   an amount split in steps (one unit refunded, then the next) lands on the same total as splitting
   it at once. Item refunds (KAN-116) use the same function.
6. **Tips.** A tip below zero, or with more decimal places than the currency has, is refused
   with `400` (`NEGATIVE_TIP`, `TIP_SCALE`). A missing tip is zero.

## Consequences

- Quotes, orders and refunds call one class, so they cannot disagree.
- The golden scenarios in `src/test/resources/scenarios/pricing`, `tax`, `tips` and
  `delivery-fees` run against the calculator (`OrderPricingScenarioTest`), and generated orders
  check that totals are never negative, tax is within half a cent of exact and line shares add
  up (`OrderPricingPropertiesTest`).
- A change to a rounding rule is one change here, a decision log entry and new scenario rows.
