package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.DrawerSession;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Drawer sessions in the current tenant. */
public interface DrawerSessionRepository extends Repository<DrawerSession, UUID> {

  /**
   * Saves a session and writes it at once, so a second open session on a till fails here.
   *
   * @param session the session
   * @return the saved session
   */
  DrawerSession saveAndFlush(DrawerSession session);

  /**
   * A till's open session.
   *
   * @param deviceId the till
   * @return the session, or empty when its drawer is closed
   */
  Optional<DrawerSession> findByDeviceIdAndClosedAtIsNull(UUID deviceId);

  /**
   * A till's open session, locked until the transaction ends, so whatever changes the cash in the
   * drawer takes turns with counting it.
   *
   * @param deviceId the till
   * @return the session, or empty when its drawer is closed
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<DrawerSession> findLockedByDeviceIdAndClosedAtIsNull(UUID deviceId);

  /**
   * The newest session of a till, open or closed.
   *
   * @param deviceId the till
   * @return the session, or empty when its drawer was never opened
   */
  Optional<DrawerSession> findFirstByDeviceIdOrderByOpenedAtDescIdDesc(UUID deviceId);

  /**
   * One of a location's sessions.
   *
   * @param id the session
   * @param locationId the location
   * @return the session, or empty when the location has no such session
   */
  Optional<DrawerSession> findByIdAndLocationId(UUID id, UUID locationId);

  /**
   * One of a location's sessions, locked until the transaction ends.
   *
   * @param id the session
   * @param locationId the location
   * @return the session, or empty when the location has no such session
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<DrawerSession> findLockedByIdAndLocationId(UUID id, UUID locationId);

  /**
   * A session.
   *
   * @param id the session
   * @return the session, or empty when there is none
   */
  Optional<DrawerSession> findById(UUID id);

  /**
   * Pages a location's sessions.
   *
   * @param locationId the location
   * @param pageable the page and its order
   * @return the page
   */
  Page<DrawerSession> findByLocationId(UUID locationId, Pageable pageable);
}
