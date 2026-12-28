package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.OperatorAccessSession;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Operators' sessions inside a restaurant (KAN-349). */
public interface OperatorAccessSessionRepository extends Repository<OperatorAccessSession, UUID> {

  /**
   * Saves a new session and writes it now, so its id can go into the token.
   *
   * @param session the session
   * @return the saved session
   */
  OperatorAccessSession saveAndFlush(OperatorAccessSession session);

  /**
   * An operator's session, open or not.
   *
   * @param id the session a token names
   * @param operatorId the operator the token names
   * @param tenantId the restaurant the token names
   * @return the session, or empty when there is none like that
   */
  Optional<OperatorAccessSession> findByIdAndOperatorIdAndTenantId(
      UUID id, UUID operatorId, UUID tenantId);

  /**
   * An operator's sessions that are still open.
   *
   * @param operatorId the operator
   * @param now the time of the check
   * @return the sessions, one for each restaurant they are in
   */
  @BoundedResult("one for each restaurant an operator entered within the hour")
  @Query(
      """
      select s from OperatorAccessSession s
      where s.operatorId = :operatorId and s.endedAt is null and s.expiresAt > :now
      """)
  List<OperatorAccessSession> findOpen(UUID operatorId, Instant now);

  /**
   * Ends a session.
   *
   * @param id the session
   * @param now the time to record
   * @return 1 when this ended it, 0 when it had ended already
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update OperatorAccessSession s set s.endedAt = :now
      where s.id = :id and s.endedAt is null and s.expiresAt > :now
      """)
  int end(UUID id, Instant now);

  /**
   * Ends an operator's earlier sessions in a restaurant, so they have one there at most.
   *
   * @param operatorId the operator
   * @param tenantId the restaurant
   * @param now the time to record
   * @return how many were ended
   */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(
      """
      update OperatorAccessSession s set s.endedAt = :now
      where s.operatorId = :operatorId and s.tenantId = :tenantId
        and s.endedAt is null and s.expiresAt > :now
      """)
  int endAllOf(UUID operatorId, UUID tenantId, Instant now);

  /**
   * Ends every operator's session in a restaurant. The persistence context keeps what the caller
   * loaded, because it runs inside the restaurant's own change.
   *
   * @param tenantId the restaurant
   * @param now the time to record
   * @return how many were ended
   */
  @Modifying(flushAutomatically = true)
  @Query(
      """
      update OperatorAccessSession s set s.endedAt = :now
      where s.tenantId = :tenantId and s.endedAt is null and s.expiresAt > :now
      """)
  int endAllIn(UUID tenantId, Instant now);
}
