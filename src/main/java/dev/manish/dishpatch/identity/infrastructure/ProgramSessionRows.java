package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Outside programs' sessions (KAN-372). Each change names the state it starts from, so of two
 * requests with one code or refresh token only the first changes anything. That is why these are
 * statements and not an entity: the protocol reads and writes in separate transactions.
 */
@Component
public class ProgramSessionRows {

  private static final String INSERT =
      """
      INSERT INTO program_sessions (id, tenant_id, connection_id, resource, redirect_uri,
        code_challenge, code_hash, expires_at)
      SELECT :id, c.tenant_id, c.id, :resource, :redirectUri, :codeChallenge, :codeHash, :expiresAt
        FROM program_connections c WHERE c.tenant_id = :tenantId AND c.id = :connectionId
      """;

  private static final String FIND =
      """
      SELECT s.id, s.connection_id, c.user_id, c.program_id, c.scopes, s.resource, s.redirect_uri,
             s.code_challenge, s.code_hash, s.code_used_at, s.family_hash, s.refresh_token_hash,
             s.previous_token_hash, s.refreshed_at, s.expires_at, s.created_at
        FROM program_sessions s
        JOIN program_connections c ON c.tenant_id = s.tenant_id AND c.id = s.connection_id
       WHERE s.tenant_id = :tenantId AND s.id = :id
      """;

  /**
   * Only a session whose person may still let programs in: they work here as an owner or manager,
   * and the restaurant's switch is on.
   */
  private static final String STILL_ALLOWED =
      """
         AND EXISTS (SELECT 1 FROM staff_sign_in_settings g
                      WHERE g.tenant_id = s.tenant_id AND g.programs_allowed)
         AND EXISTS (SELECT 1 FROM users u
                       JOIN user_roles r ON r.tenant_id = u.tenant_id AND r.user_id = u.id
                      WHERE u.tenant_id = c.tenant_id AND u.id = c.user_id
                        AND u.status = 'ACTIVE' AND r.role IN ('OWNER', 'MANAGER'))
      """;

  /**
   * Taken before any change of a session. Taking access back deletes the connection and then its
   * sessions, so both go in the same order and never wait for each other.
   */
  private static final String LOCK_CONNECTION =
      """
      SELECT c.id FROM program_connections c
       WHERE c.tenant_id = :tenantId
         AND c.id = (SELECT s.connection_id FROM program_sessions s
                      WHERE s.tenant_id = :tenantId AND s.id = :id)
         FOR UPDATE
      """;

  private static final String REDEEM =
      """
      UPDATE program_sessions
         SET code_used_at = :now, family_hash = :family, refresh_token_hash = :next,
             refreshed_at = :now, expires_at = :expiresAt
       WHERE tenant_id = :tenantId AND id = :id AND code_hash = :presented
         AND code_used_at IS NULL AND expires_at > :now
      """;

  private static final String ROTATE =
      """
      UPDATE program_sessions
         SET previous_token_hash = refresh_token_hash, refresh_token_hash = :next,
             refreshed_at = :now, expires_at = :expiresAt
       WHERE tenant_id = :tenantId AND id = :id AND refresh_token_hash = :presented
         AND expires_at > :now
      """;

  private static final String CONNECTION_USED =
      """
      UPDATE program_connections SET last_used_at = :now
       WHERE tenant_id = :tenantId AND id = :connectionId
      """;

  /** Once a day is enough to keep a program registered, and spares its row a write each time. */
  private static final String PROGRAM_USED =
      """
      UPDATE outside_programs p SET last_used_at = :now
        FROM program_connections c
       WHERE c.tenant_id = :tenantId AND c.id = :connectionId AND p.id = c.program_id
         AND p.last_used_at < :dayBefore
      """;

  private static final String END =
      """
      DELETE FROM program_sessions WHERE tenant_id = :tenantId AND id = :id
      """;

  private static final String END_UNUSED_CONNECTION =
      """
      DELETE FROM program_connections c
       WHERE c.tenant_id = :tenantId AND c.id = :connectionId
         AND NOT EXISTS (SELECT 1 FROM program_sessions s
                          WHERE s.tenant_id = c.tenant_id AND s.connection_id = c.id)
      """;

  /** The same people as {@link #STILL_ALLOWED}, by who they are and the program they let in. */
  private static final String CONNECTED =
      """
      SELECT c.id, max(CASE WHEN r.role = 'OWNER' THEN 1 ELSE 0 END) AS owns
        FROM program_sessions s
        JOIN program_connections c ON c.tenant_id = s.tenant_id AND c.id = s.connection_id
        JOIN outside_programs p ON p.id = c.program_id
        JOIN users u ON u.tenant_id = c.tenant_id AND u.id = c.user_id
        JOIN user_roles r ON r.tenant_id = u.tenant_id AND r.user_id = u.id
        JOIN staff_sign_in_settings g ON g.tenant_id = c.tenant_id
       WHERE s.tenant_id = :tenantId AND s.id = :id
         AND c.user_id = :userId AND p.client_id = :clientId
         AND u.status = 'ACTIVE' AND r.role IN ('OWNER', 'MANAGER') AND g.programs_allowed
       GROUP BY c.id
      """;

  private static final String LOCK_SWITCH =
      """
      SELECT programs_allowed FROM staff_sign_in_settings
       WHERE tenant_id = :tenantId FOR SHARE
      """;

  private final TenantJdbc jdbc;

  /**
   * Reads and writes sessions.
   *
   * @param jdbc runs the statements
   */
  ProgramSessionRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Starts a session with the code a program exchanges for its first tokens.
   *
   * @param id the session, which the code names
   * @param connectionId the connection it belongs to
   * @param request what the program asked for
   * @param codeHash the code's hash
   * @param expiresAt when the code stops working
   */
  public void insert(
      UUID id, UUID connectionId, CodeRequest request, String codeHash, Instant expiresAt) {
    jdbc.sql(INSERT)
        .param("id", id)
        .param("connectionId", connectionId)
        .param("resource", request.resource())
        .param("redirectUri", request.redirectUri())
        .param("codeChallenge", request.codeChallenge())
        .param("codeHash", codeHash)
        .param("expiresAt", utc(expiresAt))
        .update();
  }

  /**
   * Finds a session of a person who may still let programs in.
   *
   * @param id the session
   * @return the session, or empty when it ended or its person may not
   */
  public Optional<ProgramSession> findUsable(UUID id) {
    return find(FIND + STILL_ALLOWED, id);
  }

  /**
   * Finds a session, whatever its person may do now.
   *
   * @param id the session
   * @return the session, or empty when it ended
   */
  public Optional<ProgramSession> findAny(UUID id) {
    return find(FIND, id);
  }

  private Optional<ProgramSession> find(String sql, UUID id) {
    return jdbc.sql(sql).param("id", id).query(ProgramSessionRows::session).optional();
  }

  /**
   * Exchanges the code for the first refresh token.
   *
   * @param id the session
   * @param presented the code's hash
   * @param next the refresh token's hash
   * @param family the hash of what every refresh token of the session shares
   * @param now the time
   * @param expiresAt when the refresh token stops working
   * @return whether the code was still good
   */
  public boolean redeem(
      UUID id, String presented, String next, String family, Instant now, Instant expiresAt) {
    return exchange(
        id,
        now,
        () ->
            jdbc.sql(REDEEM)
                .param("family", family)
                .param("id", id)
                .param("presented", presented)
                .param("next", next)
                .param("now", utc(now))
                .param("expiresAt", utc(expiresAt))
                .update());
  }

  /**
   * Exchanges the refresh token for the next one.
   *
   * @param id the session
   * @param presented the refresh token's hash
   * @param next the next one's hash
   * @param now the time
   * @param expiresAt when the next one stops working
   * @return whether the refresh token was still good
   */
  public boolean rotate(UUID id, String presented, String next, Instant now, Instant expiresAt) {
    return exchange(
        id,
        now,
        () ->
            jdbc.sql(ROTATE)
                .param("id", id)
                .param("presented", presented)
                .param("next", next)
                .param("now", utc(now))
                .param("expiresAt", utc(expiresAt))
                .update());
  }

  private boolean exchange(UUID id, Instant now, IntSupplier change) {
    Optional<UUID> connection = lockConnection(id);
    if (connection.isEmpty() || change.getAsInt() == 0) {
      return false;
    }
    jdbc.sql(CONNECTION_USED)
        .param("connectionId", connection.get())
        .param("now", utc(now))
        .update();
    jdbc.sql(PROGRAM_USED)
        .param("connectionId", connection.get())
        .param("now", utc(now))
        .param("dayBefore", utc(now.minus(Duration.ofDays(1))))
        .update();
    return true;
  }

  private Optional<UUID> lockConnection(UUID session) {
    return jdbc.sql(LOCK_CONNECTION).param("id", session).query(UUID.class).optional();
  }

  /**
   * Ends a session, and its connection when this was the last one.
   *
   * @param id the session
   */
  public void end(UUID id) {
    lockConnection(id)
        .ifPresent(connection -> {
          jdbc.sql(END).param("id", id).update();
          jdbc.sql(END_UNUSED_CONNECTION).param("connectionId", connection).update();
        });
  }

  /**
   * A person's connection to a program, while both may still read the restaurant's data and the
   * session their token was given for goes on.
   *
   * @param id the session
   * @param userId the person
   * @param clientId the program, by the id it registered
   * @return the connection, or empty once either lost access
   */
  public Optional<Connected> findConnected(UUID id, UUID userId, String clientId) {
    return jdbc.sql(CONNECTED)
        .param("id", id)
        .param("userId", userId)
        .param("clientId", clientId)
        .query((row, number) ->
            new Connected(row.getObject("id", UUID.class), row.getInt("owns") == 1))
        .optional();
  }

  /**
   * Whether the restaurant lets outside programs in, held until the transaction ends so that nobody
   * turns it off in between.
   *
   * @return true when it does
   */
  public boolean lockAllowed() {
    return jdbc.sql(LOCK_SWITCH).query(Boolean.class).optional().orElse(false);
  }

  /**
   * Deletes sessions that expired, in every tenant.
   *
   * @param cutoff sessions that expired before this time are deleted
   * @return how many were deleted
   */
  public int deleteExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM program_sessions WHERE expires_at < ?")
        .param(utc(cutoff))
        .update();
  }

  /**
   * Deletes what programs asked for before a time, in every tenant (KAN-399).
   *
   * @param cutoff calls made before this time are deleted
   * @return how many were deleted
   */
  public int deleteCallsBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM program_calls WHERE created_at < ?")
        .param(utc(cutoff))
        .update();
  }

  /**
   * Deletes connections left with no session, in every tenant.
   *
   * @param cutoff only connections last approved before this time, so one that is being approved
   *     again at this moment stays
   */
  public void deleteUnusedConnectionsBefore(Instant cutoff) {
    jdbc.acrossTenants(
            """
            DELETE FROM program_connections c
             WHERE c.approved_at < ?
               AND NOT EXISTS (SELECT 1 FROM program_sessions s
                                WHERE s.tenant_id = c.tenant_id AND s.connection_id = c.id)
            """)
        .param(utc(cutoff))
        .update();
  }

  /**
   * Deletes programs that nobody is connected to.
   *
   * @param cutoff only programs last used, or registered, before this time
   * @return how many were deleted
   */
  public int deleteUnusedProgramsBefore(Instant cutoff) {
    return jdbc.acrossTenants(
            """
            DELETE FROM outside_programs p
             WHERE p.last_used_at < ?
               AND NOT EXISTS (SELECT 1 FROM program_connections c WHERE c.program_id = p.id)
            """)
        .param(utc(cutoff))
        .update();
  }

  private static ProgramSession session(ResultSet row, int number) throws SQLException {
    return new ProgramSession(
        row.getObject("id", UUID.class),
        row.getObject("user_id", UUID.class),
        row.getObject("program_id", UUID.class),
        List.of((String[]) row.getArray("scopes").getArray()),
        new CodeRequest(
            row.getString("resource"),
            row.getString("redirect_uri"),
            row.getString("code_challenge")),
        row.getString("code_hash"),
        row.getObject("code_used_at") != null,
        row.getString("family_hash"),
        row.getString("refresh_token_hash"),
        row.getString("previous_token_hash"),
        instant(row, "refreshed_at"),
        instant(row, "expires_at"),
        instant(row, "created_at"));
  }

  private static @Nullable Instant instant(ResultSet row, String column) throws SQLException {
    OffsetDateTime value = row.getObject(column, OffsetDateTime.class);
    return value == null ? null : value.toInstant();
  }

  private static OffsetDateTime utc(Instant time) {
    return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
  }

  /**
   * The parts of a program's request that its token request has to match.
   *
   * @param resource the address the tokens are for
   * @param redirectUri where the code goes
   * @param codeChallenge what the program's secret for this request hashes to
   */
  public record CodeRequest(String resource, String redirectUri, String codeChallenge) {}

  /**
   * A session.
   *
   * @param id the session
   * @param userId the person the program acts for
   * @param programId the program
   * @param scopes what the program may do
   * @param request what the program asked for
   * @param codeHash the code's hash
   * @param codeUsed whether the code was exchanged
   * @param familyHash the hash of what its refresh tokens share, or null before the first
   * @param refreshTokenHash the current refresh token's hash, or null before the first
   * @param previousTokenHash the hash of the one it replaced, or null when there was none
   * @param refreshedAt when that token was given out, or null before the first
   * @param expiresAt when the code, or the refresh token once there is one, stops working
   * @param startedAt when the person approved it
   */
  public record ProgramSession(
      UUID id,
      UUID userId,
      UUID programId,
      List<String> scopes,
      CodeRequest request,
      String codeHash,
      boolean codeUsed,
      @Nullable String familyHash,
      @Nullable String refreshTokenHash,
      @Nullable String previousTokenHash,
      @Nullable Instant refreshedAt,
      Instant expiresAt,
      Instant startedAt) {}

  /**
   * A connection in use.
   *
   * @param id the connection
   * @param byOwner whether the person who let the program in is an owner, not a manager
   */
  public record Connected(UUID id, boolean byOwner) {}
}
