package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.delivery.domain.Delivery;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves deliveries for the current tenant. */
public interface DeliveryRepository extends Repository<Delivery, UUID> {

  /**
   * Saves a delivery and writes it now, so a second one for the same order fails here.
   *
   * @param delivery the delivery
   * @return the saved delivery
   */
  Delivery saveAndFlush(Delivery delivery);

  /**
   * Finds a delivery.
   *
   * @param id its id
   * @return the delivery, or empty when the tenant has none with this id
   */
  Optional<Delivery> findById(UUID id);

  /**
   * Finds an order's delivery.
   *
   * @param orderId the order
   * @return the delivery, or empty when the order has none
   */
  Optional<Delivery> findByOrderId(UUID orderId);
}
