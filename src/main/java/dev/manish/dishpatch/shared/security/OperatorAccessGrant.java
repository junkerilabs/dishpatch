package dev.manish.dishpatch.shared.security;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What the token of an operator working inside a tenant is tied to (KAN-349).
 *
 * @param sessionId the access session
 * @param codeEnteredAt when the operator last entered an authenticator code
 * @param expiresAt when the session ends
 * @param tokenVersion the operator account's token version, so a disable or a changed role refuses
 *     the token at once
 */
public record OperatorAccessGrant(
    UUID sessionId, Instant codeEnteredAt, Instant expiresAt, long tokenVersion) {

  /** Checks the parts are present. */
  public OperatorAccessGrant {
    Objects.requireNonNull(sessionId, "sessionId");
    Objects.requireNonNull(codeEnteredAt, "codeEnteredAt");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }
}
