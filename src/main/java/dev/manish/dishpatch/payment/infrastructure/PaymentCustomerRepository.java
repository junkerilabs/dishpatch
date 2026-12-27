package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Customers' Stripe customers in the current tenant (KAN-113). */
public interface PaymentCustomerRepository extends Repository<PaymentCustomer, UUID> {

  /**
   * Saves a customer and writes it now, so a second one for the same person and account fails here.
   *
   * @param customer the customer
   * @return the saved customer
   */
  PaymentCustomer saveAndFlush(PaymentCustomer customer);

  /**
   * A person's Stripe customer at a connected account.
   *
   * @param userId the signed-in customer
   * @param accountId Stripe's id for the connected account
   * @return the customer, or empty before their first need of one
   */
  Optional<PaymentCustomer> findByUserIdAndAccountId(UUID userId, String accountId);

  /**
   * A person's Stripe customers at every connected account.
   *
   * @param userId the signed-in customer
   * @return the customers
   */
  @BoundedResult("one row per connected account the person saved a card at")
  List<PaymentCustomer> findByUserId(UUID userId);

  /**
   * Forgets a Stripe customer.
   *
   * @param customer the customer
   */
  void delete(PaymentCustomer customer);
}
