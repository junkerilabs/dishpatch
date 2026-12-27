package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.payment.infrastructure.PaymentCustomerRepository;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * What the payment module keeps about a customer: which Stripe customers hold their saved cards
 * (KAN-113). The cards themselves are only at Stripe, so the export names where they are.
 */
@Component
class SavedCardRecords implements CustomerRecords {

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

  @Override
  public Map<String, List<?>> export(CustomerIdentity person) {
    return Map.of(
        "savedCardAccounts",
        customers.findByUserId(person.userId()).stream().map(SavedCardAccount::of).toList());
  }

  /**
   * Forgets a person's Stripe customers and has Stripe delete them with their cards. The task is
   * stored in the caller's transaction, so Stripe is asked only when the erasure really happened,
   * and asked again when it does not answer.
   *
   * @param person the customer
   */
  @Override
  public void erase(CustomerIdentity person) {
    for (PaymentCustomer customer : customers.findByUserId(person.userId())) {
      scheduler.scheduleIfNotExists(
          SavedCardRemovalTask.TASK
              .instance("%s:%s".formatted(customer.getAccountId(), customer.getExternalId()))
              .data(SavedCardRemovalTask.of(customer.getAccountId(), customer.getExternalId()))
              .scheduledTo(clock.instant()));
      customers.delete(customer);
    }
  }

  /**
   * Where a customer's saved cards are.
   *
   * @param stripeAccount the restaurant's account at Stripe
   * @param stripeCustomer the customer's id on that account
   * @param since when they first saved or were offered a saved card there
   */
  record SavedCardAccount(String stripeAccount, String stripeCustomer, Instant since) {

    static SavedCardAccount of(PaymentCustomer customer) {
      return new SavedCardAccount(
          customer.getAccountId(), customer.getExternalId(), customer.getCreatedAt());
    }
  }
}
