package dev.manish.dishpatch.identity.application;

/**
 * Where a person's sign-in session lives (KAN-364). A refresh token works only for the kind it was
 * issued for.
 */
public enum SessionKind {

  /** A browser, which keeps the refresh token in a cookie that no script can read. */
  BROWSER,

  /** An app on the person's own phone or tablet, which keeps it in the device's secure storage. */
  APP
}
