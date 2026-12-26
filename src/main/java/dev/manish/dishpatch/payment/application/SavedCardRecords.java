package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.payment.infrastructure.PaymentCustomerRepository;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Erases what the payment module keeps about a person: their Stripe customers (KAN-113). */
@Component
public class SavedCardRecords {

  private final PaymentCustomerRepository customers;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the component.
   *
   * @param customers the people's Stripe customers
   * @param scheduler deletes them at Stripe once the erasure commits
   * @param clock the current time
   */
  SavedCardRecords(PaymentCustomerRepository customers, SchedulerClient scheduler, Clock clock) {
    this.customers = customers;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Forgets a person's Stripe customers and has Stripe delete them with their cards. The task is
   * stored in the caller's transaction, so Stripe is asked only when the erasure really happened,
   * and asked again when it does not answer.
   *
   * @param userId the person
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void erase(UUID userId) {
    for (PaymentCustomer customer : customers.findByUserId(userId)) {
      scheduler.scheduleIfNotExists(
          SavedCardRemovalTask.TASK
              .instance(
                  "%s:%s".formatted(customer.getAccountId(), customer.getExternalId()))
              .data(SavedCardRemovalTask.of(customer.getAccountId(), customer.getExternalId()))
              .scheduledTo(clock.instant()));
      customers.delete(customer);
    }
  }
}
