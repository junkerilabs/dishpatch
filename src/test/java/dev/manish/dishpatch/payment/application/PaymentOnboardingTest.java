package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.Address;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectAccounts;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectAccounts.NewAccount;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Onboarding creates one account per location, reuses it and audits each change (KAN-214). */
class PaymentOnboardingTest {

  private static final Instant NOW = Instant.parse("2026-12-21T21:00:00Z");
  private static final URI RETURN_PAGE = URI.create("https://admin.example/settings/payments");
  private static final URI REFRESH_PAGE = URI.create("https://admin.example/settings/refresh");
  private static final OnboardingLink LINK =
      new OnboardingLink(URI.create("https://connect.stripe.com/setup/e/1"), NOW.plusSeconds(300));

  private final UUID tenantId = UUID.randomUUID();
  private final UUID locationId = UUID.randomUUID();
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
  private final StripeConnectAccounts stripe = mock(StripeConnectAccounts.class);
  private final PaymentDomainRegistration domains = mock(PaymentDomainRegistration.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final PaymentOnboarding onboarding =
      new PaymentOnboarding(
          locations,
          accounts,
          stripe,
          domains,
          new StripeConnectProperties(
              RETURN_PAGE,
              REFRESH_PAGE,
              URI.create("https://admin.example/connected"),
              Duration.ofMinutes(15)),
          new TransactionTemplate(mock(PlatformTransactionManager.class)),
          events,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(tenantId);
    when(locations.find(locationId))
        .thenReturn(
            Optional.of(
                new LocationProfile(
                    locationId,
                    "Main Street",
                    new Address("1 Main St", "", "New York", "NY", "10001", "US"),
                    "+12125550123",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    true)));
    when(accounts.saveAndFlush(any(PaymentAccount.class))).thenAnswer(call -> call.getArgument(0));
    when(stripe.onboardingLink(anyString(), any(URI.class), any(URI.class))).thenReturn(LINK);
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void start_withNoAccount_createsOne_forTheLocation_andAuditsBoth() {
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.empty());
    when(stripe.create(any(NewAccount.class))).thenReturn("acct_1");

    assertThat(onboarding.start(locationId)).isEqualTo(LINK);

    verify(stripe).create(new NewAccount(tenantId, locationId, "Main Street", "US", "USD"));
    ArgumentCaptor<PaymentAccount> saved = ArgumentCaptor.forClass(PaymentAccount.class);
    verify(accounts).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getExternalId()).isEqualTo("acct_1");
    assertThat(saved.getValue().getLocationId()).isEqualTo(locationId);
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events, times(2)).publishEvent(audited.capture());
    assertThat(audited.getAllValues())
        .extracting(AuditEvent::action)
        .containsExactly(PaymentOnboarding.ACCOUNT_CREATED, PaymentOnboarding.ONBOARDING_STARTED);
    verify(domains).register("acct_1");
  }

  @Test
  void start_again_reusesTheAccount_andGivesNewLinkBackToThisLocation() {
    when(accounts.findByLocationId(locationId))
        .thenReturn(Optional.of(new PaymentAccount(locationId, "acct_1")));

    assertThat(onboarding.start(locationId)).isEqualTo(LINK);

    verify(stripe, never()).create(any());
    verify(domains, never()).register(anyString());
    verify(stripe)
        .onboardingLink(
            "acct_1",
            URI.create("%s?location=%s".formatted(RETURN_PAGE, locationId)),
            URI.create("%s?location=%s".formatted(REFRESH_PAGE, locationId)));
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(audited.capture());
    assertThat(audited.getValue().action()).isEqualTo(PaymentOnboarding.ONBOARDING_STARTED);
    assertThat(audited.getValue().targetId()).isEqualTo(locationId.toString());
  }

  @Test
  void start_whenAnotherRequestSavedTheAccountFirst_usesThatAccount() {
    PaymentAccount theirs = new PaymentAccount(locationId, "acct_1");
    when(accounts.findByLocationId(locationId))
        .thenReturn(Optional.empty())
        .thenReturn(Optional.of(theirs));
    when(stripe.create(any(NewAccount.class))).thenReturn("acct_1");
    when(accounts.saveAndFlush(any(PaymentAccount.class)))
        .thenThrow(
            new DataIntegrityViolationException("uq_payment_accounts_tenant_id_location_id"));

    assertThat(onboarding.start(locationId)).isEqualTo(LINK);

    verify(stripe).onboardingLink(eq("acct_1"), any(URI.class), any(URI.class));
    ArgumentCaptor<AuditEvent> audited = ArgumentCaptor.forClass(AuditEvent.class);
    verify(events).publishEvent(audited.capture());
    assertThat(audited.getValue().action()).isEqualTo(PaymentOnboarding.ONBOARDING_STARTED);
  }

  @Test
  void account_whenAnotherWriteWonTheRace_appliesStripesAnswerToTheNewRow() {
    PaymentAccount account = new PaymentAccount(locationId, "acct_1");
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.of(account));
    when(stripe.status("acct_1")).thenReturn(new AccountStatus(true, true, true, List.of()));
    when(accounts.saveAndFlush(any(PaymentAccount.class)))
        .thenThrow(new ObjectOptimisticLockingFailureException(PaymentAccount.class, locationId))
        .thenAnswer(call -> call.getArgument(0));

    assertThat(onboarding.account(locationId))
        .hasValueSatisfying(read -> assertThat(read.canCharge()).isTrue());
    verify(accounts, times(2)).saveAndFlush(account);
  }

  @Test
  void account_whenEveryWriteLosesTheRace_givesUp() {
    PaymentAccount account = new PaymentAccount(locationId, "acct_1");
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.of(account));
    when(stripe.status("acct_1")).thenReturn(new AccountStatus(true, true, true, List.of()));
    when(accounts.saveAndFlush(any(PaymentAccount.class)))
        .thenThrow(new ObjectOptimisticLockingFailureException(PaymentAccount.class, locationId));

    assertThatThrownBy(() -> onboarding.account(locationId))
        .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    verify(accounts, times(PaymentOnboarding.WRITE_ATTEMPTS)).saveAndFlush(account);
  }

  @Test
  void start_whenStripeCannotCreateTheAccount_savesAndAuditsNothing() {
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.empty());
    DomainException down =
        new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "Stripe is down.");
    when(stripe.create(any(NewAccount.class))).thenThrow(down);

    assertThatThrownBy(() -> onboarding.start(locationId)).isSameAs(down);
    verify(accounts, never()).saveAndFlush(any());
    verify(events, never()).publishEvent(any());
  }

  @Test
  void account_whenStripeCannotBeRead_leavesTheStoredStatus() {
    PaymentAccount account = new PaymentAccount(locationId, "acct_1");
    account.report(new AccountStatus(true, true, true, List.of()), NOW.minusSeconds(60));
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.of(account));
    DomainException down =
        new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "Stripe is down.");
    when(stripe.status("acct_1")).thenThrow(down);

    assertThatThrownBy(() -> onboarding.account(locationId)).isSameAs(down);
    verify(accounts, never()).saveAndFlush(any());
    assertThat(account.statusAsOf()).contains(NOW.minusSeconds(60));
  }

  @Test
  void start_forAnotherTenantsOrArchivedLocation_isNotFound_andCallsNoStripe() {
    UUID unknown = UUID.randomUUID();
    when(locations.find(unknown)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> onboarding.start(unknown))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    verify(stripe, never()).create(any());
    verify(stripe, never()).onboardingLink(anyString(), any(), any());
  }

  @Test
  void account_beforeOnboarding_isEmpty_andCallsNoStripe() {
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.empty());

    assertThat(onboarding.account(locationId)).isEmpty();
    verify(stripe, never()).status(anyString());
  }

  @Test
  void account_copiesWhatStripeSaysNow() {
    PaymentAccount account = new PaymentAccount(locationId, "acct_1");
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.of(account));
    AccountStatus active = new AccountStatus(true, true, true, List.of());
    when(stripe.status("acct_1")).thenReturn(active);

    assertThat(onboarding.account(locationId))
        .hasValueSatisfying(read -> {
          assertThat(read.status()).isEqualTo(active);
          assertThat(read.statusAsOf()).contains(NOW);
        });
    verify(accounts).saveAndFlush(eq(account));
  }
}
