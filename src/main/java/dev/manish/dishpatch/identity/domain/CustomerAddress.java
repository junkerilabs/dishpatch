package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.locationtech.jts.geom.Point;

/**
 * A delivery address a customer saved to reuse at checkout. Only its owner reads or changes it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "customer_addresses")
public class CustomerAddress extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  private String label;

  @Column(nullable = false)
  private String line1;

  private String line2;

  @Column(nullable = false)
  private String city;

  @Column(nullable = false)
  private String region;

  @Column(nullable = false)
  private String postalCode;

  @Column(nullable = false)
  private String countryCode;

  private String instructions;

  @Column(name = "is_default", nullable = false)
  private boolean defaultAddress;

  // Filled in by geocoding for the delivery check (KAN-147, KAN-79); kept until the address moves.
  private Point point;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CustomerAddress() {}

  /**
   * A new address for a customer of the current tenant.
   *
   * @param userId the customer
   * @param details what the customer typed
   */
  public CustomerAddress(UUID userId, AddressDetails details) {
    this.userId = Objects.requireNonNull(userId, "userId");
    apply(details);
  }

  /**
   * Replaces what the customer typed. A different street address clears the point until it is
   * geocoded again.
   *
   * @param details the new details
   */
  public void change(AddressDetails details) {
    apply(details);
  }

  // Not overridable, so the constructor can call it; change() stays proxy-friendly for Hibernate.
  private void apply(AddressDetails details) {
    Objects.requireNonNull(details, "details");
    boolean moved =
        !(Objects.equals(line1, details.line1())
            && Objects.equals(line2, details.line2())
            && Objects.equals(city, details.city())
            && Objects.equals(region, details.region())
            && Objects.equals(postalCode, details.postalCode())
            && Objects.equals(countryCode, details.countryCode().toUpperCase(Locale.ROOT)));
    if (moved) {
      point = null;
    }
    label = details.label();
    line1 = details.line1();
    line2 = details.line2();
    city = details.city();
    region = details.region();
    postalCode = details.postalCode();
    countryCode = details.countryCode().toUpperCase(Locale.ROOT);
    instructions = details.instructions();
  }

  /**
   * Stores where the address is, once it has been geocoded for a delivery check.
   *
   * @param point the point in WGS 84
   */
  public void locate(Point point) {
    this.point = Objects.requireNonNull(point, "point");
  }

  /**
   * Makes this the address checkout suggests first, or stops it being that.
   *
   * @param isDefault whether it is the default
   */
  public void markDefault(boolean isDefault) {
    this.defaultAddress = isDefault;
  }

  /**
   * The customer the address belongs to.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * What the customer typed.
   *
   * @return the details
   */
  public AddressDetails getDetails() {
    return new AddressDetails(
        label, line1, line2, city, region, postalCode, countryCode, instructions);
  }

  /**
   * Whether checkout suggests this address first.
   *
   * @return true for the customer's default address
   */
  public boolean isDefault() {
    return defaultAddress;
  }

  /**
   * Where the address is on the map.
   *
   * @return the point, or empty until it is geocoded
   */
  public Optional<Point> getPoint() {
    return Optional.ofNullable(point);
  }

  /**
   * The version If-Match compares.
   *
   * @return the row version
   */
  public long getVersion() {
    return version;
  }

  /**
   * What a customer types for an address.
   *
   * @param label a name such as Home or Work, or null
   * @param line1 street and number
   * @param line2 apartment or unit, or null
   * @param city the city or town
   * @param region the state or region
   * @param postalCode the ZIP or postal code
   * @param countryCode the ISO 3166-1 alpha-2 country code
   * @param instructions notes for the driver, or null
   */
  public record AddressDetails(
      String label,
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode,
      String instructions) {

    /** Checks the required parts. */
    public AddressDetails {
      Objects.requireNonNull(line1, "line1");
      Objects.requireNonNull(city, "city");
      Objects.requireNonNull(region, "region");
      Objects.requireNonNull(postalCode, "postalCode");
      Objects.requireNonNull(countryCode, "countryCode");
    }
  }
}
