package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.DrawerMovement;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Cash moved without a sale, in the current tenant. */
public interface DrawerMovementRepository extends Repository<DrawerMovement, UUID> {

  /**
   * Saves a movement and writes it at once.
   *
   * @param movement the movement
   * @return the saved movement
   */
  DrawerMovement saveAndFlush(DrawerMovement movement);

  /**
   * A session's movements.
   *
   * @param drawerSessionId the session
   * @return the movements, oldest first
   */
  @BoundedResult("one shift at one till")
  List<DrawerMovement> findByDrawerSessionIdOrderByCreatedAtAscIdAsc(UUID drawerSessionId);
}
