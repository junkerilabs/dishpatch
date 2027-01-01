package dev.manish.dishpatch.payment.domain;

/** Which of Stripe's payment forms a customer pays in. A saved card session is for one of them. */
public enum CardForm {
  /** The form of Stripe.js, on the website. */
  WEB,
  /** The form of Stripe's kit for phones, in a restaurant's own app (KAN-415). */
  APP
}
