package dev.manish.dishpatch.shared.security;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * What a token for an outside program says (KAN-372).
 *
 * @param userId the person the program acts for
 * @param tenantId their restaurant
 * @param clientId the program, by the id it registered
 * @param sessionId the program's session, which one approval starts
 * @param resource the one address the token is good for
 * @param scopes what the program may do there
 * @param timeToLive how long the token works
 */
public record ProgramAccessGrant(
    UUID userId,
    UUID tenantId,
    String clientId,
    UUID sessionId,
    String resource,
    List<String> scopes,
    Duration timeToLive) {

  /** Requires every part, so no token leaves out whose it is or what it opens. */
  public ProgramAccessGrant {
    Objects.requireNonNull(userId, "userId");
    Objects.requireNonNull(tenantId, "tenantId");
    Objects.requireNonNull(clientId, "clientId");
    Objects.requireNonNull(sessionId, "sessionId");
    Objects.requireNonNull(resource, "resource");
    Objects.requireNonNull(timeToLive, "timeToLive");
    scopes = List.copyOf(scopes);
  }
}
