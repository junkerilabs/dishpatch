package dev.manish.dishpatch.shared.security;

import java.time.Instant;
import java.util.Objects;

/**
 * A signed access token and when it stops being valid.
 *
 * @param value the compact JWT, sent by the client as {@code Authorization: Bearer <value>}
 * @param expiresAt when the token expires
 */
public record IssuedAccessToken(String value, Instant expiresAt) {

  /** Requires both parts. */
  public IssuedAccessToken {
    Objects.requireNonNull(value, "value");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the token out, so it never reaches a log. */
  @Override
  public String toString() {
    return "IssuedAccessToken[expiresAt=" + expiresAt + "]";
  }
}
