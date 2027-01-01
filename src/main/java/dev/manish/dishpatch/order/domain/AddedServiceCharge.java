package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.ServiceCharge;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;

/**
 * The service charge on an order, or that staff took it off (KAN-492). What it comes to is one of
 * the order's amounts.
 *
 * @param percent the share of the food and drink, or null once it was taken off
 * @param taxed whether it is taxed like the food
 * @param origin where it comes from
 */
@Embeddable
public record AddedServiceCharge(
    @Column(name = "service_charge_percent") BigDecimal percent,
    @Column(name = "service_charge_taxed", nullable = false) boolean taxed,
    @Enumerated(EnumType.STRING) @Column(name = "service_charge_origin") Origin origin) {

  /** None, and nobody decided so. */
  public static final AddedServiceCharge NONE = new AddedServiceCharge(null, false, null);

  /** Staff took it off. The number of guests does not bring it back. */
  public static final AddedServiceCharge REMOVED =
      new AddedServiceCharge(null, false, Origin.REMOVED);

  /**
   * A charge at the owner's setting.
   *
   * @param charge the percent and whether it is taxed
   * @param origin where it comes from
   * @return the charge as an order keeps it
   */
  public static AddedServiceCharge of(ServiceCharge charge, Origin origin) {
    return new AddedServiceCharge(
        charge.percent(), charge.taxed(), Objects.requireNonNull(origin, "origin"));
  }

  /**
   * What the pricing rules need of it.
   *
   * @return the charge, or empty for none
   */
  public Optional<ServiceCharge> charge() {
    return Optional.ofNullable(percent).map(share -> new ServiceCharge(share, taxed));
  }

  /** Where a service charge comes from. */
  public enum Origin {
    /** The number of guests. */
    GUESTS,
    /** Staff added it. */
    STAFF,
    /** Staff took it off. */
    REMOVED
  }
}
