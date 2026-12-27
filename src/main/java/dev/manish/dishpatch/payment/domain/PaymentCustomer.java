package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.UUID;

/**
 * The Stripe customer that holds a signed-in customer's saved cards at one connected account
 * (KAN-113). Only Stripe's ids are kept; the cards stay at Stripe.
 */
@Entity
@Table(name = "payment_customers")
public class PaymentCustomer extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String accountId;

  @Column(nullable = false)
  private String externalId;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected PaymentCustomer() {}

  /**
   * A new Stripe customer.
   *
   * @param userId the signed-in customer
   * @param accountId Stripe's id for the connected account
   * @param externalId Stripe's id for the customer on that account
   */
  public PaymentCustomer(UUID userId, String accountId, String externalId) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.externalId = Objects.requireNonNull(externalId, "externalId");
  }

  /**
   * Replaces a Stripe customer the restaurant deleted in its own Dashboard.
   *
   * @param newExternalId Stripe's id for the new customer
   */
  public void replace(String newExternalId) {
    this.externalId = Objects.requireNonNull(newExternalId, "newExternalId");
  }

  /**
   * The signed-in customer.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * Stripe's id for the connected account.
   *
   * @return such as {@code acct_123}
   */
  public String getAccountId() {
    return accountId;
  }

  /**
   * Stripe's id for the customer.
   *
   * @return such as {@code cus_123}
   */
  public String getExternalId() {
    return externalId;
  }
}
