package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A delivery service that a location's managers put on its tills, such as DoorDash. It is never
 * deleted, only switched off, so the version of a location's ways to pay only grows.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "till_delivery_services")
public class TillDeliveryService extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  @Enumerated(EnumType.STRING)
  private PaymentProvider service;

  @Column(nullable = false)
  private boolean shown;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected TillDeliveryService() {}

  /**
   * A service that the location's tills get a button for.
   *
   * @param locationId the location
   * @param service Grubhub, DoorDash or Uber Eats
   */
  public TillDeliveryService(UUID locationId, PaymentProvider service) {
    if (!service.isDeliveryService()) {
      throw new IllegalArgumentException("%s is no delivery service".formatted(service));
    }
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.service = service;
    this.shown = true;
  }

  /**
   * Switches its button on or off. What was paid with it stays as it is.
   *
   * @param shown whether tills offer it
   */
  public void show(boolean shown) {
    this.shown = shown;
  }

  /**
   * Which service it is.
   *
   * @return Grubhub, DoorDash or Uber Eats
   */
  public PaymentProvider getService() {
    return service;
  }

  /**
   * Whether tills offer it.
   *
   * @return false once a manager switched it off
   */
  public boolean isShown() {
    return shown;
  }

  /**
   * How often it was changed.
   *
   * @return the version, from 0
   */
  public long getVersion() {
    return version;
  }
}
