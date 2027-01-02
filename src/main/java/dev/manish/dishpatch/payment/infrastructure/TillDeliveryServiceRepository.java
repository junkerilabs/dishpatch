package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.TillDeliveryService;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves which delivery services each location's tills offer. */
public interface TillDeliveryServiceRepository extends Repository<TillDeliveryService, UUID> {

  /**
   * Saves one and writes it now.
   *
   * @param service the delivery service
   * @return the saved row
   */
  TillDeliveryService saveAndFlush(TillDeliveryService service);

  /**
   * A location's delivery services, the ones switched off too.
   *
   * @param locationId the location
   * @return all of them
   */
  @BoundedResult("there are three services")
  List<TillDeliveryService> findByLocationId(UUID locationId);

  /**
   * Whether the location's tills offer any.
   *
   * @param locationId the location
   * @return true when at least one is switched on
   */
  boolean existsByLocationIdAndShownIsTrue(UUID locationId);
}
