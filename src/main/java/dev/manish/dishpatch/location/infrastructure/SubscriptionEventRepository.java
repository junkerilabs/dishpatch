package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.SubscriptionEvent;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** The history of the bound tenant's location billing. */
public interface SubscriptionEventRepository extends Repository<SubscriptionEvent, UUID> {

  /**
   * Records a change.
   *
   * @param event the change
   * @return the saved change
   */
  SubscriptionEvent save(SubscriptionEvent event);

  /**
   * A location's latest changes.
   *
   * @param locationId the location
   * @return up to 20 changes, newest first
   */
  @BoundedResult("limited to the 20 newest by the method name")
  List<SubscriptionEvent> findFirst20ByLocationIdOrderByCreatedAtDescIdDesc(UUID locationId);
}
