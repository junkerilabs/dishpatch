package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.ExistingAccountConnection.Answer;
import dev.manish.dishpatch.payment.domain.ConnectState;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.ConnectStateRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeAuthorization;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectAccounts;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Connecting an existing Stripe account through OAuth, with one-use states (KAN-220). */
class ExistingAccountConnectionTest {

  private static final Instant NOW = Instant.parse("2026-12-21T21:00:00Z");
  private static final URI REDIRECT = URI.create("https://admin.example/connected");
  private static final AccountStatus ACTIVE = new AccountStatus(true, true, true, List.of());

  private final UUID locationId = UUID.randomUUID();
  private final UUID ownerId = UUID.randomUUID();
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final PaymentAccountRepository accounts = mock(PaymentAccountRepository.class);
  private final ConnectStateRepository states = mock(ConnectStateRepository.class);
  private final StripeAuthorization authorization = mock(StripeAuthorization.class);
  private final StripeConnectAccounts stripe = mock(StripeConnectAccounts.class);
  private final PaymentDomainRegistration domains = mock(PaymentDomainRegistration.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final ExistingAccountConnection connection =
      new ExistingAccountConnection(
          locations,
          accounts,
          states,
          authorization,
          stripe,
          domains,
          new StripeConnectProperties(
              URI.create("https://admin.example/payments"),
              URI.create("https://admin.example/refresh"),
              REDIRECT,
              Duration.ofMinutes(15)),
          new TransactionTemplate(mock(PlatformTransactionManager.class)),
          events,
          Clock.fixed(NOW, ZoneOffset.UTC));
  private final AtomicReference<String> issued = new AtomicReference<>();

  @BeforeEach
  void setUp() {
    when(locations.find(locationId)).thenReturn(Optional.of(mock(LocationProfile.class)));
    when(accounts.findByLocationId(locationId)).thenReturn(Optional.empty());
    when(accounts.saveAndFlush(any(PaymentAccount.class))).thenAnswer(call -> call.getArgument(0));
    when(authorization.authorizeUrl(anyString(), eq(REDIRECT)))
        .thenAnswer(call -> {
          issued.set(call.getArgument(0));
          return URI.create("https://connect.stripe.com/oauth/authorize?state=x");
        });
    when(states.saveAndFlush(any(ConnectState.class)))
        .thenAnswer(call -> {
          ConnectState state = call.getArgument(0);
          when(states.findByTokenHash(OpaqueTokens.hash(issued.get())))
              .thenReturn(Optional.of(state));
          return state;
        });
  }

  @Test
  void start_givesStripesPage_andKeepsOnlyTheStatesHash() {
    OnboardingLink link = connection.start(locationId, ownerId);

    assertThat(link.url().getHost()).isEqualTo("connect.stripe.com");
    assertThat(link.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    ArgumentCaptor<ConnectState> saved = ArgumentCaptor.forClass(ConnectState.class);
    verify(states).saveAndFlush(saved.capture());
    assertThat(saved.getValue())
        .extracting("tokenHash")
        .isEqualTo(OpaqueTokens.hash(issued.get()))
        .isNotEqualTo(issued.get());
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECT_STARTED));
  }

  @Test
  void complete_exchangesTheCodeOnce_andStoresOnlyTheAccountId() {
    connection.start(locationId, ownerId);
    when(authorization.exchange("ac_code")).thenReturn("acct_1Existing");
    when(stripe.status("acct_1Existing")).thenReturn(ACTIVE);

    PaymentAccount account =
        connection.complete(locationId, ownerId, new Answer(issued.get(), "ac_code", null));

    assertThat(account.getExternalId()).isEqualTo("acct_1Existing");
    assertThat(account.canCharge()).isTrue();
    verify(domains).register("acct_1Existing");
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECTED));
    assertRefused(
        () -> connection.complete(locationId, ownerId, new Answer(issued.get(), "ac_code", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    verify(authorization).exchange("ac_code");
  }

  @Test
  void complete_forAnotherOwnerOrForgedState_changesNothing() {
    connection.start(locationId, ownerId);
    UUID anotherOwner = UUID.randomUUID();

    assertRefused(
        () ->
            connection.complete(
                locationId, anotherOwner, new Answer(issued.get(), "ac_code", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    assertRefused(
        () -> connection.complete(locationId, ownerId, new Answer("forged", "ac_code", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    verify(authorization, never()).exchange(anyString());
    verify(accounts, never()).saveAndFlush(any());
    // One failure each: the other owner's, then the forged state's.
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECT_FAILED, anotherOwner));
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECT_FAILED));
  }

  @Test
  void complete_whenStripeRefusesTheCode_isAuditedAsFailed() {
    connection.start(locationId, ownerId);
    when(authorization.exchange("ac_expired"))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_CONNECT_REFUSED, "expired"));

    assertRefused(
        () ->
            connection.complete(locationId, ownerId, new Answer(issued.get(), "ac_expired", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECT_FAILED));
    verify(accounts, never()).saveAndFlush(any());
  }

  @Test
  void complete_whenStripeCannotBeReached_letsTheOwnerTryTheSameAnswerAgain() {
    connection.start(locationId, ownerId);
    when(authorization.exchange("ac_code"))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "down"))
        .thenReturn("acct_1Existing");
    when(stripe.status("acct_1Existing")).thenReturn(ACTIVE);
    Answer answer = new Answer(issued.get(), "ac_code", null);

    assertRefused(
        () -> connection.complete(locationId, ownerId, answer),
        PaymentErrorCode.PAYMENT_PROVIDER_FAILED);
    assertThat(connection.complete(locationId, ownerId, answer).getExternalId())
        .isEqualTo("acct_1Existing");
  }

  @Test
  void complete_whenTheStatusCannotBeRead_keepsTheAccountAnyway() {
    connection.start(locationId, ownerId);
    when(authorization.exchange("ac_code")).thenReturn("acct_1Existing");
    when(stripe.status("acct_1Existing"))
        .thenThrow(new DomainException(PaymentErrorCode.PAYMENT_PROVIDER_FAILED, "slow"));

    PaymentAccount account =
        connection.complete(locationId, ownerId, new Answer(issued.get(), "ac_code", null));

    assertThat(account.getExternalId()).isEqualTo("acct_1Existing");
    assertThat(account.canCharge()).isFalse();
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECTED));
  }

  @Test
  void complete_withNoState_isRefused() {
    assertRefused(
        () -> connection.complete(locationId, ownerId, new Answer(null, "ac_code", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    verify(states, never()).findByTokenHash(anyString());
  }

  @Test
  void complete_thatLosesTheRaceForTheState_isRefusedAndAudited() {
    // The commit of the other callback's use of the state wins; this one's fails the same way.
    when(states.findByTokenHash(OpaqueTokens.hash("raced")))
        .thenThrow(new ObjectOptimisticLockingFailureException(ConnectState.class, "state"));

    assertRefused(
        () -> connection.complete(locationId, ownerId, new Answer("raced", "ac_code", null)),
        PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
    verify(authorization, never()).exchange(anyString());
    verify(events).publishEvent(audit(ExistingAccountConnection.CONNECT_FAILED));
  }

  @Test
  void complete_whenTheOwnerDeclined_saysSo() {
    connection.start(locationId, ownerId);

    assertThatThrownBy(() ->
            connection.complete(
                locationId, ownerId, new Answer(issued.get(), null, "access_denied")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> {
              assertThat(error.code()).isEqualTo(PaymentErrorCode.PAYMENT_CONNECT_REFUSED);
              assertThat(error.getMessage()).contains("declined");
            });
    verify(authorization, never()).exchange(anyString());
  }

  @Test
  void aLocationWithAnAccount_cannotConnectAnother() {
    when(accounts.findByLocationId(locationId))
        .thenReturn(Optional.of(new PaymentAccount(locationId, "acct_1Onboarding")));

    assertRefused(
        () -> connection.start(locationId, ownerId), PaymentErrorCode.PAYMENT_ACCOUNT_EXISTS);
  }

  @Test
  void anAccountAlreadyConnectedElsewhere_isRefused() {
    connection.start(locationId, ownerId);
    when(authorization.exchange("ac_code")).thenReturn("acct_1Taken");
    when(stripe.status("acct_1Taken")).thenReturn(ACTIVE);
    when(accounts.saveAndFlush(any(PaymentAccount.class)))
        .thenThrow(new DataIntegrityViolationException("uq_payment_accounts_provider_external_id"));

    assertRefused(
        () -> connection.complete(locationId, ownerId, new Answer(issued.get(), "ac_code", null)),
        PaymentErrorCode.PAYMENT_ACCOUNT_EXISTS);
    verify(domains, never()).register(anyString());
  }

  @Test
  void unknownLocations_areNotFound() {
    UUID unknown = UUID.randomUUID();
    when(locations.find(unknown)).thenReturn(Optional.empty());

    assertRefused(() -> connection.start(unknown, ownerId), PlatformErrorCode.NOT_FOUND);
  }

  private AuditEvent audit(String action) {
    return audit(action, ownerId);
  }

  private AuditEvent audit(String action, UUID actor) {
    return argThat((AuditEvent event) ->
        event.action().equals(action)
            && event.actorId().equals(actor)
            && event.targetId().equals(locationId.toString()));
  }

  private static void assertRefused(Runnable call, ErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }
}
