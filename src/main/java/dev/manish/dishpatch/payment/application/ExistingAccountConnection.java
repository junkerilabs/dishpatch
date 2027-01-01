package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.ConnectState;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.ConnectStateRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeAuthorization;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectAccounts;
import dev.manish.dishpatch.payment.infrastructure.StripeConnectProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Connects a restaurant's existing Stripe account to a location through Stripe's OAuth (KAN-220),
 * so it keeps its bank details, payout history and statement name. New restaurants use hosted
 * onboarding instead ({@link PaymentOnboarding}), as Stripe recommends.
 *
 * <p>The owner gets a single-use state tied to the location and to them. When Stripe sends them
 * back, the state is used up first, then the code is exchanged once; only the account id is kept. A
 * declined, expired, reused or forged answer leaves the location as it was. Stripe is called
 * outside any database transaction.
 */
@Service
public class ExistingAccountConnection {

  /** Audited when an owner is sent to Stripe to connect an existing account. */
  static final String CONNECT_STARTED = "PAYMENT_ACCOUNT_CONNECT_STARTED";

  /** Audited when an existing account was connected to a location. */
  static final String CONNECTED = "PAYMENT_ACCOUNT_CONNECTED";

  /** Audited when an owner came back without a connected account. */
  static final String CONNECT_FAILED = "PAYMENT_ACCOUNT_CONNECT_FAILED";

  private final LocationProfiles locations;
  private final PaymentAccountRepository accounts;
  private final ConnectStateRepository states;
  private final StripeAuthorization authorization;
  private final StripeConnectAccounts stripe;
  private final PaymentDomainRegistration domains;
  private final StripeConnectProperties properties;
  private final TransactionTemplate transactions;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param locations checks the location exists in the current tenant
   * @param accounts the locations' connected accounts
   * @param states the single-use OAuth states
   * @param authorization Stripe's OAuth
   * @param stripe reads the connected account's status
   * @param domains gets Apple Pay and Google Pay ready on the account
   * @param properties where Stripe sends the owner back, and how long they have
   * @param transactions runs each write in its own short transaction
   * @param events publishes audit events
   * @param clock the time now
   */
  public ExistingAccountConnection(
      LocationProfiles locations,
      PaymentAccountRepository accounts,
      ConnectStateRepository states,
      StripeAuthorization authorization,
      StripeConnectAccounts stripe,
      PaymentDomainRegistration domains,
      StripeConnectProperties properties,
      TransactionTemplate transactions,
      ApplicationEventPublisher events,
      Clock clock) {
    this.locations = locations;
    this.accounts = accounts;
    this.states = states;
    this.authorization = authorization;
    this.stripe = stripe;
    this.domains = domains;
    this.properties = properties;
    this.transactions = transactions;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Gives the owner Stripe's page for connecting their existing account to the location.
   *
   * @param locationId the location in the current tenant
   * @param ownerId the owner asking
   * @return the page and when its state expires
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND}, {@link
   *     PaymentErrorCode#PAYMENT_ACCOUNT_EXISTS} when the location already has an account, or
   *     {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} when Dishpatch has no Connect client id
   */
  public OnboardingLink start(UUID locationId, UUID ownerId) {
    requireLocation(locationId);
    requireNoAccount(locationId);
    String state = OpaqueTokens.generate();
    Instant expiresAt = clock.instant().plus(properties.oauthStateLifetime());
    OnboardingLink link =
        new OnboardingLink(
            authorization.authorizeUrl(state, properties.oauthRedirectUrl()), expiresAt);
    transactions.executeWithoutResult(status -> {
      states.saveAndFlush(
          new ConnectState(locationId, ownerId, OpaqueTokens.hash(state), expiresAt));
      audit(CONNECT_STARTED, AuditEvent.Outcome.SUCCESS, ownerId, locationId);
    });
    return link;
  }

  /**
   * Finishes the connection with what Stripe sent the owner back with.
   *
   * @param locationId the location in the current tenant
   * @param ownerId the owner coming back
   * @param answer Stripe's answer
   * @return the connected account
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_CONNECT_REFUSED} when the owner
   *     declined, or the state is unknown, expired, used or not theirs, or Stripe refused the code;
   *     {@link PaymentErrorCode#PAYMENT_ACCOUNT_EXISTS} when the location already has an account,
   *     or that account belongs to another location; or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public PaymentAccount complete(UUID locationId, UUID ownerId, Answer answer) {
    requireLocation(locationId);
    if (!claim(answer.state(), locationId, ownerId)
        || answer.code() == null
        || answer.code().isBlank()) {
      auditFailure(ownerId, locationId);
      throw refused(
          answer.declined()
              ? "The Stripe account was not connected because access was declined."
              : "This connection link has expired or was already used. Please start again.");
    }
    String accountId;
    try {
      requireNoAccount(locationId);
      accountId = authorization.exchange(answer.code());
    } catch (DomainException failure) {
      if (failure.code() == PaymentErrorCode.PAYMENT_PROVIDER_FAILED) {
        // Stripe was not reached, so its code is still good: the owner may try again.
        release(answer.state());
      }
      auditFailure(ownerId, locationId);
      throw failure;
    }
    PaymentAccount connected;
    try {
      connected = connect(locationId, ownerId, accountId);
    } catch (RuntimeException failure) {
      auditFailure(ownerId, locationId);
      throw failure;
    }
    domains.register(accountId);
    return connected;
  }

  /**
   * Uses the state once. A second callback with the same state that loses the race on the row's
   * version is refused like a used state.
   */
  private boolean claim(String state, UUID locationId, UUID ownerId) {
    if (state == null || state.isBlank()) {
      return false;
    }
    Instant now = clock.instant();
    try {
      return Boolean.TRUE.equals(
          transactions.execute(status ->
              states
                  .findByTokenHash(OpaqueTokens.hash(state))
                  .map(found -> found.use(locationId, ownerId, now))
                  .orElse(false)));
    } catch (OptimisticLockingFailureException usedMeanwhile) {
      return false;
    }
  }

  private void release(String state) {
    transactions.executeWithoutResult(status ->
        states.findByTokenHash(OpaqueTokens.hash(state)).ifPresent(ConnectState::release));
  }

  private PaymentAccount connect(UUID locationId, UUID ownerId, String accountId) {
    // Stripe has used the code up by now, so the account is kept even when its status cannot be
    // read; the next read of the location's account asks Stripe again.
    Optional<PaymentAccount.AccountStatus> accountStatus = readStatus(accountId);
    Instant asOf = clock.instant();
    try {
      return transactions.execute(status -> {
        PaymentAccount account = new PaymentAccount(locationId, accountId);
        accountStatus.ifPresent(reported -> account.report(reported, asOf));
        PaymentAccount saved = accounts.saveAndFlush(account);
        audit(CONNECTED, AuditEvent.Outcome.SUCCESS, ownerId, locationId);
        return saved;
      });
    } catch (DataIntegrityViolationException taken) {
      // The location got an account meanwhile, or the Stripe account is already another
      // location's.
      throw new DomainException(
          PaymentErrorCode.PAYMENT_ACCOUNT_EXISTS,
          "This Stripe account or location is already connected.");
    }
  }

  private Optional<PaymentAccount.AccountStatus> readStatus(String accountId) {
    try {
      return Optional.of(stripe.status(accountId));
    } catch (DomainException unreachable) {
      if (unreachable.code() != PaymentErrorCode.PAYMENT_PROVIDER_FAILED) {
        throw unreachable;
      }
      return Optional.empty();
    }
  }

  private void auditFailure(UUID ownerId, UUID locationId) {
    transactions.executeWithoutResult(
        status -> audit(CONNECT_FAILED, AuditEvent.Outcome.FAILURE, ownerId, locationId));
  }

  private void requireLocation(UUID locationId) {
    if (locations.find(locationId).isEmpty()) {
      throw new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such location.");
    }
  }

  private void requireNoAccount(UUID locationId) {
    if (accounts.findByLocationId(locationId).isPresent()) {
      throw new DomainException(
          PaymentErrorCode.PAYMENT_ACCOUNT_EXISTS, "This location already has a Stripe account.");
    }
  }

  private void audit(String action, AuditEvent.Outcome outcome, UUID ownerId, UUID locationId) {
    events.publishEvent(
        new AuditEvent(action, outcome, ownerId, PaymentOnboarding.TARGET, locationId.toString()));
  }

  private static DomainException refused(String message) {
    return new DomainException(PaymentErrorCode.PAYMENT_CONNECT_REFUSED, message);
  }

  /**
   * What Stripe sent the owner back with.
   *
   * @param state the state Dishpatch gave
   * @param code the code to exchange, absent when the owner declined
   * @param error Stripe's error, such as {@code access_denied}, when the owner declined
   */
  public record Answer(String state, String code, String error) {

    /**
     * Whether the owner declined on Stripe's page.
     *
     * @return {@code true} when Stripe sent an error back
     */
    public boolean declined() {
      return error != null && !error.isBlank();
    }
  }
}
