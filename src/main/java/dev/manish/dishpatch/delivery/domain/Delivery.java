package dev.manish.dishpatch.delivery.domain;

import dev.manish.dishpatch.order.DeliveryStatus;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One order's delivery by DoorDash (KAN-150). It is saved before DoorDash is asked, and its id is
 * the id DoorDash knows it by, so a booking whose answer was lost is found again instead of made
 * twice.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "deliveries")
public class Delivery extends TenantOwnedEntity {

  /** A longer problem text is cut. */
  static final int MAX_PROBLEM_LENGTH = 1000;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private DeliveryStatus status;

  private String trackingUrl;

  private String supportReference;

  private Instant pickupAt;

  private Instant dropoffAt;

  private String problem;

  @Column(updatable = false)
  private String currency;

  @Column(updatable = false)
  private BigDecimal guestFee;

  private BigDecimal fee;

  private BigDecimal tip;

  @Version private long version; // skipcq: JAVA-E1065, JAVA-W1025 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Delivery() {}

  /**
   * A delivery about to be booked.
   *
   * @param locationId the order's location
   * @param orderId the order
   * @param guestFee the delivery fee its guest paid
   */
  public Delivery(UUID locationId, UUID orderId, Money guestFee) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.currency = guestFee.currency().getCurrencyCode();
    this.guestFee = guestFee.amount();
    this.status = DeliveryStatus.REQUESTED;
  }

  /**
   * Takes over what DoorDash reports. A status only moves the delivery on, so a report that comes
   * late changes nothing it already passed. Any report shows that the delivery is booked.
   *
   * @param report what DoorDash says about it now
   */
  public void follow(DeliveryReport report) {
    report.fee().flatMap(this::money).ifPresent(charged -> fee = charged.amount());
    report.tip().flatMap(this::money).ifPresent(passedOn -> tip = passedOn.amount());
    report.trackingUrl().ifPresent(url -> trackingUrl = url);
    report.supportReference().ifPresent(reference -> supportReference = reference);
    report.pickupAt().ifPresent(at -> pickupAt = at);
    report.dropoffAt().ifPresent(at -> dropoffAt = at);
    DeliveryStatus reported = report.status().orElse(DeliveryStatus.WAITING_FOR_DRIVER);
    if (status.movesTo(reported)) {
      status = reported;
      problem = null;
      if (reported == DeliveryStatus.CANCELLED) {
        notice(
            "DoorDash cancelled this delivery (%s). Send the order another way."
                .formatted(report.cancellationReason().orElse("no reason given")));
      }
    }
  }

  /** Records that the restaurant called it off, so nothing is left to do. */
  public void callOff() {
    if (status != DeliveryStatus.DELIVERED) {
      status = DeliveryStatus.CANCELLED;
      problem = null;
    }
  }

  /**
   * Records that it could not be booked. One that turned out to be booked stays as it is.
   *
   * @param why what staff have to do now
   */
  public void fail(String why) {
    if (status == DeliveryStatus.REQUESTED) {
      status = DeliveryStatus.FAILED;
      notice(why);
    }
  }

  /**
   * Tells staff about something without changing where the delivery stands.
   *
   * @param text what staff have to know or do
   */
  public void notice(String text) {
    problem = text.substring(0, Math.min(text.length(), MAX_PROBLEM_LENGTH));
  }

  /**
   * Removes the page that shows where the customer lives, and DoorDash's explanation, which can
   * quote the address, once they deleted their account.
   */
  public void removeTracking() {
    trackingUrl = null;
    problem = null;
  }

  /**
   * The order's location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The order.
   *
   * @return the order id
   */
  public UUID getOrderId() {
    return orderId;
  }

  /**
   * The id DoorDash knows the delivery by.
   *
   * @return the external id
   */
  public String getExternalId() {
    return getId().toString();
  }

  /**
   * Where the delivery stands.
   *
   * @return the status
   */
  public DeliveryStatus getStatus() {
    return status;
  }

  /**
   * The page where the customer follows the driver.
   *
   * @return the address, or empty before it is booked
   */
  public Optional<String> getTrackingUrl() {
    return Optional.ofNullable(trackingUrl);
  }

  /**
   * What to quote to DoorDash's support.
   *
   * @return the reference, or empty before it is booked
   */
  public Optional<String> getSupportReference() {
    return Optional.ofNullable(supportReference);
  }

  /**
   * When the driver is expected at the restaurant.
   *
   * @return the time, or empty while unknown
   */
  public Optional<Instant> getPickupAt() {
    return Optional.ofNullable(pickupAt);
  }

  /**
   * When the order is expected at the customer's.
   *
   * @return the time, or empty while unknown
   */
  public Optional<Instant> getDropoffAt() {
    return Optional.ofNullable(dropoffAt);
  }

  /**
   * What DoorDash charges the restaurant for it, without the tip, as it last reported. DoorDash
   * decides whether a cancelled delivery is charged.
   *
   * @return the fee, or empty while unknown
   */
  public Optional<Money> getFee() {
    return money(fee);
  }

  /**
   * The driver's tip, which DoorDash charges the restaurant on top of its fee.
   *
   * @return the tip, or empty while unknown
   */
  public Optional<Money> getTip() {
    return money(tip);
  }

  /**
   * Says that DoorDash charges much more for the delivery than its guest paid, while it is under
   * way.
   *
   * @param margin how much more is fine, in the order's currency
   * @return what staff read, or empty when it does not or that is unknown
   */
  public Optional<String> costWarning(BigDecimal margin) {
    if (fee == null
        || guestFee == null
        || status.isFinal()
        || fee.subtract(guestFee).compareTo(margin) <= 0) {
      return Optional.empty();
    }
    return Optional.of(
        "DoorDash charges %s %s for this delivery, and the guest paid %s for it."
            .formatted(fee.toPlainString(), currency, guestFee.toPlainString()));
  }

  /** An amount DoorDash gave in cents; empty for a delivery booked before amounts were kept. */
  private Optional<Money> money(long minorUnits) {
    return Optional.ofNullable(currency)
        .map(Currency::getInstance)
        .map(known ->
            new Money(BigDecimal.valueOf(minorUnits, known.getDefaultFractionDigits()), known));
  }

  private Optional<Money> money(BigDecimal amount) {
    return Optional.ofNullable(amount)
        .map(known -> new Money(known, Currency.getInstance(currency)));
  }

  /**
   * What staff have to know or do.
   *
   * @return the text, or empty while all is well
   */
  public Optional<String> getProblem() {
    return Optional.ofNullable(problem);
  }
}
