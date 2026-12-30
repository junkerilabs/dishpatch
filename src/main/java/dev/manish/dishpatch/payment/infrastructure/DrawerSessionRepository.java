package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.DrawerSession;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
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
}
