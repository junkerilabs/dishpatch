package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.Locations;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.SavedCards.CardSetup;
import dev.manish.dishpatch.payment.domain.CardForm;
import dev.manish.dishpatch.payment.domain.PaymentCustomer;
import dev.manish.dishpatch.payment.domain.SavedCard;
import dev.manish.dishpatch.payment.domain.SavedCardSession;
import dev.manish.dishpatch.payment.infrastructure.PaymentCustomerRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeClients;
import dev.manish.dishpatch.payment.infrastructure.StripeClients.StripeAccount;
import dev.manish.dishpatch.payment.infrastructure.StripeCustomers;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class SavedCardsTest {

  private static final String ACCOUNT_ID = "acct_1";
  private static final String PUBLISHABLE_KEY = TestData.secret("pk_test_", 24);
  private static final SavedCard VISA = new SavedCard("pm_1", "visa", "4242", 12L, 2030L, true);

  private final UUID tenantId = UUID.randomUUID();
  private final UUID userId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final String firstKey = "customer-%s-%s".formatted(ACCOUNT_ID, userId);
  private final StripeAccount account = new StripeAccount(null, ACCOUNT_ID, PUBLISHABLE_KEY);
  private final Locations locations = mock(Locations.class);
  private final StripeClients clients = mock(StripeClients.class);
  private final StripeCustomers stripe = mock(StripeCustomers.class);
  private final PaymentCustomerRepository customers = mock(PaymentCustomerRepository.class);
  private final SavedCards cards = new SavedCards(locations, clients, stripe, customers);
  private TenantContext.Scope tenant;

  @BeforeEach
  void aLocationThatTakesCards() {
    tenant = TenantContext.open(tenantId);
    when(locations.isActive(locationId)).thenReturn(true);
    when(clients.account(locationId)).thenReturn(account);
    when(clients.chargingAccount(locationId)).thenReturn(account);
    when(customers.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void theFirstSession_makesTheCustomer_andKeepsOnlyItsId() {
    Instant expiry = Instant.parse("2026-12-26T12:30:00Z");
    when(stripe.create(account, tenantId, userId, firstKey)).thenReturn("cus_1");
    when(stripe.openSession(account, "cus_1", CardForm.APP))
        .thenReturn(Optional.of(new SavedCardSession("cus_1", "cuss_secret", expiry)));

    SavedCards.CardSession opened = cards.openSession(userId, locationId, CardForm.APP);

    assertThat(opened.session().clientSecret()).isEqualTo("cuss_secret");
    assertThat(opened.session().customerId()).isEqualTo("cus_1");
    assertThat(opened.session().expiresAt()).isEqualTo(expiry);
    assertThat(opened.publishableKey()).isEqualTo(PUBLISHABLE_KEY);
    assertThat(opened.stripeAccount()).isEqualTo(ACCOUNT_ID);
    assertThat(opened.toString()).doesNotContain("cuss_secret");
    verify(customers).saveAndFlush(any(PaymentCustomer.class));
  }

  @Test
  void aKnownCustomer_isUsedAgain() {
    known("cus_1");
    when(stripe.startSetup(account, "cus_1")).thenReturn(Optional.of("seti_secret"));

    CardSetup setup = cards.startSetup(userId, locationId);

    assertThat(setup.clientSecret()).isEqualTo("seti_secret");
    assertThat(setup.toString()).doesNotContain("seti_secret");
    verify(stripe, never()).create(any(), any(), any(), anyString());
  }

  @Test
  void aCustomerTheRestaurantDeleted_isReplaced() {
    PaymentCustomer customer = known("cus_gone");
    when(stripe.startSetup(account, "cus_gone")).thenReturn(Optional.empty());
    when(stripe.create(account, tenantId, userId, "%s-after-cus_gone".formatted(firstKey)))
        .thenReturn("cus_2");
    when(stripe.startSetup(account, "cus_2")).thenReturn(Optional.of("seti_secret"));

    assertThat(cards.startSetup(userId, locationId).clientSecret()).isEqualTo("seti_secret");
    assertThat(customer.getExternalId()).isEqualTo("cus_2");
  }

  @Test
  void aCustomerMissingAgain_isTheProvidersFailure() {
    when(stripe.create(account, tenantId, userId, firstKey)).thenReturn("cus_1");
    when(stripe.startSetup(account, "cus_1")).thenReturn(Optional.empty());

    refused(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, () -> cards.startSetup(userId, locationId));
  }

  @Test
  void twoRequestsAtOnce_shareTheRowTheFirstSaved() {
    PaymentCustomer saved = new PaymentCustomer(userId, ACCOUNT_ID, "cus_1");
    when(customers.findByUserIdAndAccountId(userId, ACCOUNT_ID))
        .thenReturn(Optional.empty(), Optional.of(saved));
    when(stripe.create(account, tenantId, userId, firstKey)).thenReturn("cus_1");
    when(customers.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("taken"));
    when(stripe.startSetup(account, "cus_1")).thenReturn(Optional.of("seti_secret"));

    assertThat(cards.startSetup(userId, locationId).clientSecret()).isEqualTo("seti_secret");
  }

  @Test
  void listing_andRemoving_reachOnlyTheirOwnCards() {
    assertThat(cards.list(userId, locationId)).isEmpty();
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.remove(userId, locationId, "pm_1"));
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.makeDefault(userId, locationId, "pm_1"));
    verifyNoInteractions(stripe);

    known("cus_1");
    when(stripe.cards(account, "cus_1")).thenReturn(List.of(VISA));
    when(stripe.remove(account, "cus_1", "pm_1")).thenReturn(true);
    when(stripe.makeDefault(account, "cus_1", "pm_1")).thenReturn(true);

    assertThat(cards.list(userId, locationId)).containsExactly(VISA);
    cards.makeDefault(userId, locationId, "pm_1");
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.makeDefault(userId, locationId, "pm_other"));
    cards.remove(userId, locationId, "pm_1");
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.remove(userId, locationId, "pm_other"));
  }

  @Test
  void unknownLocations_areNotFound() {
    UUID unknown = UUID.randomUUID();

    refused(PlatformErrorCode.NOT_FOUND, () -> cards.openSession(userId, unknown, CardForm.WEB));
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.startSetup(userId, unknown));
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.list(userId, unknown));
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.remove(userId, unknown, "pm_1"));
    refused(PlatformErrorCode.NOT_FOUND, () -> cards.makeDefault(userId, unknown, "pm_1"));
  }

  @Test
  void aPayment_isMadeForTheKnownCustomerOnly() {
    assertThat(cards.customerId(userId, locationId)).isEmpty();

    known("cus_1");
    assertThat(cards.customerId(userId, locationId)).contains("cus_1");
  }

  private PaymentCustomer known(String externalId) {
    PaymentCustomer customer = new PaymentCustomer(userId, ACCOUNT_ID, externalId);
    when(customers.findByUserIdAndAccountId(userId, ACCOUNT_ID)).thenReturn(Optional.of(customer));
    return customer;
  }

  private static void refused(ErrorCode code, ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
