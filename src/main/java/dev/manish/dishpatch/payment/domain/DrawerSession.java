package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The time a till's cash drawer is in use, from the cash staff put in it until they count it
 * (KAN-377). A till has at most one open session, and cash goes in and out only during one
 * (KAN-375).
 */
@Entity
@Table(name = "drawer_sessions")
public class DrawerSession extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID deviceId;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false, updatable = false)
  private BigDecimal openingFloat;

  @Column(nullable = false, updatable = false)
  private UUID openedBy;

  @Column(nullable = false, updatable = false)
  private Instant openedAt;

  private Instant closedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected DrawerSession() {}

  /**
   * Opens a till's drawer.
   *
   * @param locationId the till's location
   * @param deviceId the till
   * @param openingFloat the cash put in it
   * @param openedBy the staff member
   * @param openedAt when
   */
  public DrawerSession(
      UUID locationId, UUID deviceId, Money openingFloat, UUID openedBy, Instant openedAt) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.deviceId = Objects.requireNonNull(deviceId, "deviceId");
    if (openingFloat.isNegative()) {
      throw new IllegalArgumentException("A drawer opens with no less than nothing");
    }
    this.openingFloat = openingFloat.amount();
    this.currency = openingFloat.currency().getCurrencyCode();
    this.openedBy = Objects.requireNonNull(openedBy, "openedBy");
    this.openedAt = Objects.requireNonNull(openedAt, "openedAt");
  }

  /**
   * The till's location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The till.
   *
   * @return the paired device
   */
  public UUID getDeviceId() {
    return deviceId;
  }

  /**
   * The cash put in the drawer at the start.
   *
   * @return the amount
   */
  public Money getOpeningFloat() {
    return new Money(openingFloat, Currency.getInstance(currency));
  }

  /**
   * Who opened it.
   *
   * @return the staff member's user id
   */
  public UUID getOpenedBy() {
    return openedBy;
  }

  /**
   * When it was opened.
   *
   * @return the time
   */
  public Instant getOpenedAt() {
    return openedAt;
  }

  /**
   * When it was closed.
   *
   * @return the time, or empty while it is open
   */
  public Optional<Instant> getClosedAt() {
    return Optional.ofNullable(closedAt);
  }
}
