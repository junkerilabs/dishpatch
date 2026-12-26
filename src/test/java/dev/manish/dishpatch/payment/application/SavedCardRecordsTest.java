package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.SchedulableInstance;
import dev.manish.dishpatch.payment.application.SavedCardRecords.SavedCardAccount;
import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.payment.infrastructure.PaymentCustomerRepository;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Erasing a person's Stripe customers with the rest of their data (KAN-113). */
class SavedCardRecordsTest {

  private static final Instant NOW = Instant.parse("2027-03-17T10:00:00Z");

  private final UUID userId = UUID.randomUUID();
  private final CustomerIdentity person = new CustomerIdentity(userId, TestData.email());
  private final PaymentCustomerRepository customers = mock(PaymentCustomerRepository.class);
  private final SchedulerClient scheduler = mock(SchedulerClient.class);
  private final SavedCardRecords records =
      new SavedCardRecords(customers, scheduler, Clock.fixed(NOW, ZoneOffset.UTC));

  @Test
  void erase_forgetsEveryCustomer_andHasStripeDeleteThem() {
    PaymentCustomer first = new PaymentCustomer(userId, "acct_1", "cus_1");
    PaymentCustomer second = new PaymentCustomer(userId, "acct_2", "cus_2");
    when(customers.findByUserId(userId)).thenReturn(List.of(first, second));

    try (var tenant = TenantContext.open(UUID.randomUUID())) {
      records.erase(person);
    }

    verify(customers).delete(first);
    verify(customers).delete(second);
    @SuppressWarnings("unchecked")
    ArgumentCaptor<SchedulableInstance<SavedCardRemovalTask>> tasks =
        ArgumentCaptor.forClass(SchedulableInstance.class);
    verify(scheduler, times(2)).scheduleIfNotExists(tasks.capture());
    assertThat(tasks.getAllValues())
        .extracting(task -> task.getTaskInstance().getData())
        .extracting(SavedCardRemovalTask::accountId, SavedCardRemovalTask::customerId)
        .containsExactly(tuple("acct_1", "cus_1"), tuple("acct_2", "cus_2"));
  }

  @Test
  void export_namesWhereTheCardsAre() {
    when(customers.findByUserId(userId))
        .thenReturn(List.of(new PaymentCustomer(userId, "acct_1", "cus_1")));

    assertThat(records.export(person))
        .containsExactly(
            entry("savedCardAccounts", List.of(new SavedCardAccount("acct_1", "cus_1", null))));
  }

  @Test
  void someoneWithoutSavedCards_asksNothingOfStripe() {
    when(customers.findByUserId(any())).thenReturn(List.of());

    records.erase(person);

    verifyNoInteractions(scheduler);
  }
}
