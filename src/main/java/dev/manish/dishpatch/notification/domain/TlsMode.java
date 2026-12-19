package dev.manish.dishpatch.notification.domain;

/** How the connection to an SMTP server is protected. */
public enum TlsMode {

  /** Plain connection upgraded with STARTTLS before signing in; the upgrade is required. */
  STARTTLS,

  /** TLS from the first byte, usually on port 465. */
  IMPLICIT_TLS,

  /**
   * No encryption. Only for local test servers: refused for tenant accounts unless {@code
   * dishpatch.mail.allow-unsafe-tenant-servers} is on.
   */
  NONE
}
