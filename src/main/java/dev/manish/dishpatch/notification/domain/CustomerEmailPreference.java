package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * A signed-in customer's choice about optional emails (KAN-106). A customer without a row gets
 * every order update.
 */
@Entity
@Table(name = "customer_email_preferences")
public class CustomerEmailPreference extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false)
  private boolean orderUpdates;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected CustomerEmailPreference() {}

  /**
   * A customer's choice.
   *
   * @param userId the customer
   * @param orderUpdates whether they get order status updates
   */
  public CustomerEmailPreference(UUID userId, boolean orderUpdates) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.orderUpdates = orderUpdates;
  }

  /**
   * Changes the choice.
   *
   * @param orderUpdates whether they get order status updates
   */
  public void choose(boolean orderUpdates) {
    this.orderUpdates = orderUpdates;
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
