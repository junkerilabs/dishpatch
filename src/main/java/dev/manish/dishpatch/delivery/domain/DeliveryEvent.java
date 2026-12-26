package dev.manish.dishpatch.delivery.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One webhook DoorDash sent about a delivery (KAN-151). DoorDash gives its webhooks no id, so the
 * delivery, the event's name and the time DoorDash made it stand for one. The rest of the payload,
 * such as the driver's name and phone number, is not kept.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "delivery_events")
public class DeliveryEvent extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID deliveryId;

  @Column(nullable = false, updatable = false)
  private String name;

  @Column(nullable = false, updatable = false)
  private Instant occurredAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected DeliveryEvent() {}

  /**
   * A received event.
   *
   * @param deliveryId the delivery it is about
   * @param name DoorDash's name for it, such as {@code DASHER_PICKED_UP}
   * @param occurredAt when DoorDash made it
   */
  public DeliveryEvent(UUID deliveryId, String name, Instant occurredAt) {
    this.deliveryId = Objects.requireNonNull(deliveryId, "deliveryId");
    this.name = Objects.requireNonNull(name, "name");
    this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
  }

  /**
   * The delivery the event is about.
   *
   * @return the delivery id
   */
  public UUID getDeliveryId() {
    return deliveryId;
  }
}
