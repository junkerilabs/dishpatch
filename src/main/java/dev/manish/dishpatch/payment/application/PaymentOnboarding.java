package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.OnboardingLink;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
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
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Sets a location up to take card payments through its own Stripe connected account (KAN-214, ADR
 * 0019). Stripe is called outside any database transaction, so a slow answer holds no connection or
 * lock; each change to Dishpatch's own rows is audited.
 */
@Service
@EnableConfigurationProperties(StripeConnectProperties.class)
public class PaymentOnboarding {

  /** The audit target for every change here: the location whose payments setup changed. */
  static final String TARGET = "location";

  /** Audited when a location's connected account is created. */
  static final String ACCOUNT_CREATED = "PAYMENT_ACCOUNT_CREATED";

  /** Audited each time an owner is sent to Stripe's onboarding. */
  static final String ONBOARDING_STARTED = "PAYMENT_ONBOARDING_STARTED";

  /** How many times a status read retries its write when another write changed the row. */
  static final int WRITE_ATTEMPTS = 3;

  private static final Logger LOG = LoggerFactory.getLogger(PaymentOnboarding.class);

  /** The query parameter that tells the admin app which location came back. */
  static final String LOCATION_PARAM = "location";

  private final LocationProfiles locations;
  private final PaymentAccountRepository accounts;
  private final StripeConnectAccounts stripe;
  private final PaymentDomainRegistration domains;
  private final StripeConnectProperties properties;
  private final TransactionTemplate transactions;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param locations reads the location's name, country and currency
   * @param accounts the locations' connected accounts
   * @param stripe Stripe's Connect API
   * @param domains registers the storefront's host names on a new account
   * @param properties where onboarding returns the owner to
   * @param transactions runs each write in its own short transaction
   * @param events publishes audit events
   * @param clock the time a status was read
   */
  public PaymentOnboarding(
      LocationProfiles locations,
      PaymentAccountRepository accounts,
      StripeConnectAccounts stripe,
      PaymentDomainRegistration domains,
      StripeConnectProperties properties,
      TransactionTemplate transactions,
      ApplicationEventPublisher events,
      Clock clock) {
    this.locations = locations;
    this.accounts = accounts;
    this.stripe = stripe;
    this.domains = domains;
    this.properties = properties;
    this.transactions = transactions;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Sends the owner to Stripe's hosted onboarding for a location, creating its connected account
   * first when it has none. Asking again reuses the account and gives a new link, since a link
   * works only once.
   *
   * @param locationId the location in the current tenant
   * @return the link
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public OnboardingLink start(UUID locationId) {
    LocationProfile location = location(locationId);
    PaymentAccount account =
        accounts.findByLocationId(locationId).orElseGet(() -> create(location));
    OnboardingLink link =
        stripe.onboardingLink(
            account.getExternalId(),
            back(properties.onboardingReturnUrl(), locationId),
            back(properties.onboardingRefreshUrl(), locationId));
    transactions.executeWithoutResult(status ->
        events.publishEvent(
            new AuditEvent(
                ONBOARDING_STARTED,
                AuditEvent.Outcome.SUCCESS,
                null,
                TARGET,
                locationId.toString())));
    return link;
  }

  /**
   * A location's connected account as Stripe reports it now, copied into Dishpatch's row.
   *
   * @param locationId the location in the current tenant
   * @return the account, or empty when onboarding never started
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} or {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public Optional<PaymentAccount> account(UUID locationId) {
    location(locationId);
    Optional<PaymentAccount> found = accounts.findByLocationId(locationId);
    if (found.isEmpty()) {
      return found;
    }
    PaymentAccount.AccountStatus status = stripe.status(found.get().getExternalId());
    // The time Stripe answered, not the time of the write, so a slower overlapping read can never
    // stamp an older answer as the newer one.
    Instant asOf = clock.instant();
    // Another read or a Stripe event may update the row meanwhile. Each try re-reads it and applies
    // this answer again, which report() ignores when the stored one is newer.
    for (int attempt = 1; ; attempt++) {
      try {
        return transactions.execute(tx -> {
          PaymentAccount account = accounts.findByLocationId(locationId).orElseThrow();
          account.report(status, asOf);
          return Optional.of(accounts.saveAndFlush(account));
        });
      } catch (OptimisticLockingFailureException concurrent) {
        if (attempt == WRITE_ATTEMPTS) {
          throw concurrent;
        }
        LOG.debug(
            "Payment account of location {} changed while being read; trying again", locationId);
      }
    }
  }

  private PaymentAccount create(LocationProfile location) {
    String accountId =
        stripe.create(
            new NewAccount(
                TenantContext.require(),
                location.id(),
                location.name(),
                location.address().countryCode(),
                location.currency().getCurrencyCode()));
    PaymentAccount saved;
    try {
      saved =
          transactions.execute(status -> {
            PaymentAccount created =
                accounts.saveAndFlush(new PaymentAccount(location.id(), accountId));
            events.publishEvent(
                new AuditEvent(
                    ACCOUNT_CREATED,
                    AuditEvent.Outcome.SUCCESS,
                    null,
                    TARGET,
                    location.id().toString()));
            return created;
          });
    } catch (DataIntegrityViolationException concurrent) {
      // Another request saved the same account first; Stripe gave both the same id.
      return accounts.findByLocationId(location.id()).orElseThrow(() -> concurrent);
    }
    domains.register(accountId);
    return saved;
  }

  private LocationProfile location(UUID locationId) {
    return locations
        .find(locationId)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such location."));
  }

  private static URI back(URI page, UUID locationId) {
    return UriComponentsBuilder.fromUri(page)
        .queryParam(LOCATION_PARAM, locationId)
        .build()
        .toUri();
  }
}
