package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.PaymentAccountStopped;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.domain.PaymentAccount.AccountStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Keeps a location's connected account as Stripe reports it in webhooks (KAN-219), so Dishpatch
 * always knows whether the location can take card payments. A report older than the stored one is
 * ignored, and a disconnection is kept whatever comes after it. When the account stops taking
 * payments, {@link PaymentAccountStopped} is published and the change is audited; new card payments
 * are then refused while existing ones can still be read and refunded.
 */
@Service
public class PaymentAccountSync {

  /** Audit action when Stripe's report changed what an account can do. */
  static final String STATUS_CHANGED = "PAYMENT_ACCOUNT_STATUS_CHANGED";

  /** Audit action when the restaurant disconnected its account. */
  static final String DISCONNECTED = "PAYMENT_ACCOUNT_DISCONNECTED";

  private static final Logger LOG = LoggerFactory.getLogger(PaymentAccountSync.class);

  private final PaymentAccountRepository accounts;
  private final ApplicationEventPublisher events;

  /**
   * Creates the sync.
   *
   * @param accounts the locations' connected accounts in the current tenant
   * @param events publishes the stop and the audit events
   */
  public PaymentAccountSync(PaymentAccountRepository accounts, ApplicationEventPublisher events) {
    this.accounts = accounts;
    this.events = events;
  }

  /**
   * Applies Stripe's report of what an account can do. Call it in a transaction of the current
   * tenant.
   *
   * @param locationId the location the event was stored under
   * @param accountId the account the event is about
   * @param status what Stripe reports
   * @param asOf when Stripe reported it
   * @return {@code false} when the location has no such account, so the event is not for it
   */
  public boolean report(UUID locationId, String accountId, AccountStatus status, Instant asOf) {
    Optional<PaymentAccount> found = find(locationId, accountId);
    found.ifPresent(account -> {
      boolean couldCharge = account.canCharge();
      if (account.report(status, asOf)) {
        audit(STATUS_CHANGED, locationId);
        if (couldCharge && !account.canCharge()) {
          stopped(account, Reason.CHARGES_DISABLED);
        }
      }
    });
    return found.isPresent();
  }

  /**
   * Records that the restaurant disconnected the account from Dishpatch. Call it in a transaction
   * of the current tenant.
   *
   * @param locationId the location the event was stored under
   * @param accountId the account the event is about
   * @param at when Stripe reported it
   * @return {@code false} when the location has no such account, so the event is not for it
   */
  public boolean disconnect(UUID locationId, String accountId, Instant at) {
    Optional<PaymentAccount> found = find(locationId, accountId);
    found.ifPresent(account -> {
      boolean couldCharge = account.canCharge();
      if (account.disconnect(at)) {
        audit(DISCONNECTED, locationId);
        if (couldCharge) {
          stopped(account, Reason.DISCONNECTED);
        }
      }
    });
    return found.isPresent();
  }

  private Optional<PaymentAccount> find(UUID locationId, String accountId) {
    return accounts
        .findByLocationId(locationId)
        .filter(account -> account.getExternalId().equals(accountId));
  }

  private void stopped(PaymentAccount account, Reason reason) {
    LOG.warn(
        "Location {} can no longer take card payments on account {}: {}",
        account.getLocationId(),
        account.getExternalId(),
        reason);
    events.publishEvent(
        new PaymentAccountStopped(account.getLocationId(), account.getExternalId(), reason));
  }

  private void audit(String action, UUID locationId) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            null,
            PaymentOnboarding.TARGET,
            locationId.toString()));
  }
}
