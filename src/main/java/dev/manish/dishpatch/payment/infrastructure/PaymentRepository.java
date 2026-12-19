package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Payment;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Payments in the current tenant. */
public interface PaymentRepository extends Repository<Payment, UUID> {

  /**
   * Saves a payment and writes it at once, so a duplicate attempt fails here.
   *
   * @param payment the payment
   * @return the saved payment
   */
  Payment saveAndFlush(Payment payment);

  /**
   * Finds a payment.
   *
   * @param id the payment
   * @return the payment, or empty when the tenant has no such payment
   */
  Optional<Payment> findById(UUID id);

  /**
   * Finds a payment by the provider's id for it.
   *
   * @param externalId such as a PaymentIntent id
   * @return the payment, or empty when the tenant has no such payment
   */
  Optional<Payment> findByExternalId(String externalId);

  /**
   * An order's latest attempt.
   *
   * @param orderId the order
   * @return the attempt with the highest number, or empty when the order has none
   */
  Optional<Payment> findFirstByOrderIdOrderByAttemptDesc(UUID orderId);
}
