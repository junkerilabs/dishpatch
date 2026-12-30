package dev.manish.dishpatch.payment;

/** Why a till's drawer was opened without a sale. */
public enum DrawerMovementKind {
  /** Cash was put in, such as more change. */
  PAY_IN,
  /** Cash was taken out, such as for a delivery at the door or the safe. */
  PAY_OUT,
  /** The drawer was opened and nothing went in or out. */
  NO_SALE
}
