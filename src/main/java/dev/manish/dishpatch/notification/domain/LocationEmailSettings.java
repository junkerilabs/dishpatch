package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which order status changes a location emails its customers about, and where their replies go
 * (KAN-106). A location without a row sends every update with no reply-to address.
 */
@Entity
@Table(name = "location_email_settings")
public class LocationEmailSettings extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false)
  private boolean orderConfirmed = true;

  @Column(nullable = false)
  private boolean orderReady = true;

  @Column(nullable = false)
  private boolean orderOutForDelivery = true;

  private String replyTo;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LocationEmailSettings() {}

  /**
   * A location's settings with every update on.
   *
   * @param locationId the location
   */
  public LocationEmailSettings(UUID locationId) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
  }

  /**
   * Chooses the updates and the reply-to address.
   *
   * @param choice which updates to send, and the reply-to address or empty for none
   */
  public void choose(Choice choice) {
    this.orderConfirmed = choice.orderConfirmed();
    this.orderReady = choice.orderReady();
    this.orderOutForDelivery = choice.orderOutForDelivery();
    this.replyTo =
        choice.replyTo().map(String::strip).filter(address -> !address.isEmpty()).orElse(null);
  }

  /**
   * What the location chose.
   *
   * @return the choice
   */
  public Choice choice() {
    return new Choice(
        orderConfirmed, orderReady, orderOutForDelivery, Optional.ofNullable(replyTo));
  }

  /**
   * The location.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The version, for a conditional change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Which updates a location sends, and where replies go. A cancellation has no choice of its own:
   * the customer has to learn their order will not come and whether money comes back, so, as with
   * Square's and Toast's guest notices, it stops only with every order email, by the location's
   * {@code sendOrderEmails} setting.
   *
   * @param orderConfirmed when staff accept the order
   * @param orderReady when it is ready to pick up or hand over
   * @param orderOutForDelivery when it leaves for delivery
   * @param replyTo the reply-to address, or empty for the sender's own
   */
  public record Choice(
      boolean orderConfirmed,
      boolean orderReady,
      boolean orderOutForDelivery,
      Optional<String> replyTo) {

    /** Every update on, no reply-to address: what a location without settings gets. */
    public static final Choice DEFAULT = new Choice(true, true, true, Optional.empty());

    /**
     * Whether a status change is emailed, and which kind of email it is.
     *
     * @param status the status the order moved to
     * @return the email, or empty when the location does not send it or no email exists for it
     */
    public Optional<StatusEmail> emailFor(OrderStatus status) {
      return StatusEmail.of(status)
          .filter(email ->
              switch (email) {
                case CONFIRMED -> orderConfirmed;
                case READY -> orderReady;
                case OUT_FOR_DELIVERY -> orderOutForDelivery;
                case CANCELLED -> true;
              });
    }
  }
}
