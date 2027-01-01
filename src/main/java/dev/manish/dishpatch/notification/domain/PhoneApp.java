package dev.manish.dishpatch.notification.domain;

/** Which app a phone's push token belongs to. Each app gets only its own messages. */
public enum PhoneApp {
  /** The restaurant's own app, for its diners. */
  CUSTOMER,
  /** The app its team uses. */
  STAFF
}
