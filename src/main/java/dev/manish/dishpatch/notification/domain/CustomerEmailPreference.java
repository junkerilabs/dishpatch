package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A signed-in customer's choice about optional emails (KAN-106, KAN-69). A customer without a row
 * gets every order update and no offers.
 */
@Entity
@Table(name = "customer_email_preferences")
public class CustomerEmailPreference extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false)
  private boolean orderUpdates;

  @Column(nullable = false)
  private boolean marketingEmails;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CustomerEmailPreference() {}

  /**
   * A customer's choice.
   *
   * @param userId the customer
   * @param orderUpdates whether they get order status updates
   * @param marketingEmails whether they agreed to the restaurant's offers
   */
  public CustomerEmailPreference(UUID userId, boolean orderUpdates, boolean marketingEmails) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.orderUpdates = orderUpdates;
    this.marketingEmails = marketingEmails;
  }

  /**
   * Changes the choice.
   *
   * @param orderUpdates whether they get order status updates
   * @param marketingEmails whether they agree to the restaurant's offers
   */
  public void choose(boolean orderUpdates, boolean marketingEmails) {
    this.orderUpdates = orderUpdates;
    this.marketingEmails = marketingEmails;
  }

  /**
   * Whether they agreed to the restaurant's offers.
   *
   * @return true once they turned them on
   */
  public boolean wantsMarketingEmails() {
    return marketingEmails;
  }

  /**
   * Whether they get order status updates.
   *
   * @return true when they do
   */
  public boolean wantsOrderUpdates() {
    return orderUpdates;
  }
}
