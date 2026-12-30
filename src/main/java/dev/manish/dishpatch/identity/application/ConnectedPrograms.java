package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.infrastructure.ProgramSessionRows;
import dev.manish.dishpatch.shared.security.ConnectedProgram;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.Optional;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/**
 * Looks up whom an outside program's access token stands for, on each of its calls (KAN-396). The
 * token works for a quarter of an hour, but a connection that was taken back, a person who lost
 * their role and a restaurant that turned programs off stop it at once.
 */
public class ConnectedPrograms {

  private final ProgramSessionRows sessions;

  /**
   * Creates the lookup.
   *
   * @param sessions the connections
   */
  public ConnectedPrograms(ProgramSessionRows sessions) {
    this.sessions = sessions;
  }

  /**
   * The connection a token was given for, in the bound restaurant.
   *
   * @param sessionId the session the token names
   * @param userId the person the token names
   * @param clientId the program it names
   * @return the connection, or empty once it, the session, the person or the restaurant's switch is
   *     gone
   */
  @Transactional(readOnly = true)
  public Optional<ConnectedProgram> find(UUID sessionId, UUID userId, String clientId) {
    return sessions
        .findConnected(sessionId, userId, clientId)
        .map(found ->
            new ConnectedProgram(found.id(), TenantContext.require(), userId, found.byOwner()));
  }
}
