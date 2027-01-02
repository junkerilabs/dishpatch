package dev.manish.dishpatch.shared.security;

/** What a manager's PIN can let another person do once (KAN-363). */
public enum ApprovedAction {

  /** Cancel an order that was paid by card, which refunds the customer, or was taken at a till. */
  CANCEL_ORDER,

  /** Give a discount above what staff may give. */
  DISCOUNT,

  /** Open the cash drawer without a sale, or take money out of it. */
  CASH_DRAWER,

  /** Close the cash drawer with what was counted in it. */
  CLOSE_DRAWER,

  /** Take off a service charge that a large group gets by itself. */
  SERVICE_CHARGE,

  /** Open a closed cash drawer again, to count it once more (KAN-498). */
  REOPEN_DRAWER,

  /** Leave the sales tax off an order, for a buyer who is exempt from it. */
  TAX_EXEMPT,

  /** Take a dish off an order after the kitchen got it (KAN-508). */
  TAKE_OFF_DISH
}
