package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A code or refresh token of an outside program (KAN-372): the restaurant, the session and a random
 * secret. The first two let the token endpoint find the row, since its requests name no restaurant;
 * only the hash of the whole value proves anything.
 *
 * <p>A refresh token also carries a second secret, the same in every refresh token of its session.
 * It proves that a value we no longer accept was one of ours, so nobody ends a session with a value
 * they made up.
 *
 * @param tenantId the restaurant
 * @param sessionId the program's session there
 * @param family what the session's refresh tokens share, or null in a code
 */
record ProgramToken(UUID tenantId, UUID sessionId, @Nullable String family) {

  private static final String UUID_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
  private static final String SECRET_PATTERN = "[A-Za-z0-9_-]{43}";
  private static final Pattern FORMAT =
      Pattern.compile(
          "(%1$s)\\.(%1$s)(?:\\.(%2$s))?\\.%2$s".formatted(UUID_PATTERN, SECRET_PATTERN));

  /**
   * The start of every value of a session.
   *
   * @param tenantId the restaurant
   * @param sessionId the session
   * @return the start, with no shared secret yet
   */
  static ProgramToken ofSession(UUID tenantId, UUID sessionId) {
    return new ProgramToken(tenantId, sessionId, null);
  }

  /**
   * A new code for this session.
   *
   * @return the value, for the program alone
   */
  String newCode() {
    return "%s.%s.%s".formatted(tenantId, sessionId, OpaqueTokens.generate());
  }

  /**
   * A new refresh token for this session, of the same family as this value if it has one.
   *
   * @return the value, for the program alone
   */
  String newRefreshToken() {
    return "%s.%s.%s.%s"
        .formatted(
            tenantId,
            sessionId,
            family == null ? OpaqueTokens.generate() : family,
            OpaqueTokens.generate());
  }

  /**
   * Reads which session a value names, without checking that it belongs to it.
   *
   * @param value what a program sent
   * @return its parts, or empty for anything else
   */
  static Optional<ProgramToken> read(String value) {
    Matcher parts = FORMAT.matcher(value);
    return parts.matches()
        ? Optional.of(
            new ProgramToken(
                UUID.fromString(parts.group(1)), UUID.fromString(parts.group(2)), parts.group(3)))
        : Optional.empty();
  }

  /** Leaves the secret out, so it never reaches a log. */
  @Override
  public String toString() {
    return "ProgramToken[tenantId=%s, sessionId=%s]".formatted(tenantId, sessionId);
  }
}
