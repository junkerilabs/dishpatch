package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.CardReader;
import dev.manish.dishpatch.payment.domain.PaymentAccount;
import dev.manish.dishpatch.payment.infrastructure.PaymentAccountRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripeReaders;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * The card readers at a location's counter (KAN-374). Stripe keeps them, in the location's own
 * account; only where they stand is noted here.
 */
@Service
public class CardReaders {

  /** Stripe's ids of readers, so nothing else gets into an address at Stripe. */
  private static final Pattern READER_ID = Pattern.compile("tmr_[A-Za-z0-9_]{1,200}");

  private final PaymentAccountRepository accounts;
  private final PaymentRepository payments;
  private final LocationProfiles locations;
  private final StripeReaders stripe;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param accounts reads and saves each location's Stripe account
   * @param payments tells whether a reader is asking a guest for their card
   * @param locations the locations' names and addresses
   * @param stripe lists, pairs and removes readers
   * @param events publishes audit events
   */
  CardReaders(
      PaymentAccountRepository accounts,
      PaymentRepository payments,
      LocationProfiles locations,
      StripeReaders stripe,
      ApplicationEventPublisher events) {
    this.accounts = accounts;
    this.payments = payments;
    this.locations = locations;
    this.stripe = stripe;
    this.events = events;
  }

  /**
   * A location's readers.
   *
   * @param locationId the location
   * @param staff who asks
   * @return the readers; none before the first was paired, or where no card payments are set up
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}, or when the
   *     staff member doesn't work there
   */
  public List<ListedReader> list(UUID locationId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    return standsAt(locationId).stream()
        .flatMap(place -> stripe.list(locationId, place).stream())
        .map(ListedReader::of)
        .toList();
  }

  /**
   * Pairs the reader that shows a code.
   *
   * @param locationId the location
   * @param code the code on its screen
   * @param label what staff call it
   * @param staff the manager or owner
   * @return the reader
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_CODE_REFUSED}, {@link
   *     PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or as {@link #list} does
   */
  public ListedReader register(UUID locationId, String code, String label, StaffMember staff) {
    staff.requireWorksAt(locationId);
    String place = standsAt(locationId).orElseGet(() -> open(locationId));
    CardReader reader = stripe.register(locationId, place, code, label);
    audit("CARD_READER_ADDED", locationId, staff, reader.serialNumber());
    return ListedReader.of(reader);
  }

  /**
   * Takes a reader away.
   *
   * @param locationId the location
   * @param readerId the reader
   * @param staff the manager or owner
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_NOT_FOUND}, {@link
   *     PaymentErrorCode#CARD_READER_BUSY} or as {@link #list} does
   */
  public void remove(UUID locationId, String readerId, StaffMember staff) {
    staff.requireWorksAt(locationId);
    CardReader reader = require(locationId, readerId);
    if (payments.isAskedFor(readerId)) {
      throw StripeReaders.busy();
    }
    stripe.remove(locationId, readerId);
    audit("CARD_READER_REMOVED", locationId, staff, reader.serialNumber());
  }

  /**
   * One of a location's readers.
   *
   * @param locationId the location
   * @param readerId the reader
   * @return the reader
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_NOT_FOUND}, also for a reader
   *     of another location
   */
  CardReader require(UUID locationId, String readerId) {
    return standsAt(locationId)
        .filter(stands -> READER_ID.matcher(readerId).matches())
        .flatMap(stands ->
            stripe.find(locationId, readerId).filter(found -> found.standsAt().equals(stands)))
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.CARD_READER_NOT_FOUND,
                "This location has no such card reader. Pick another one."));
  }

  private Optional<String> standsAt(UUID locationId) {
    return accounts
        .findByLocationId(locationId)
        .filter(account -> account.disconnectedAt().isEmpty())
        .flatMap(PaymentAccount::terminalLocationId);
  }

  /** Stripe gives the same place to both of two managers who pair the first readers at once. */
  private String open(UUID locationId) {
    String place =
        stripe.open(
            locations
                .find(locationId)
                .orElseThrow(() ->
                    new DomainException(
                        PaymentErrorCode.PAYMENTS_NOT_CONFIGURED, "This location is closed.")));
    PaymentAccount account = accounts.findByLocationId(locationId).orElseThrow();
    account.standsAt(place);
    accounts.saveAndFlush(account);
    return place;
  }

  private void audit(String action, UUID locationId, StaffMember staff, String serialNumber) {
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.operator() ? null : staff.userId(),
                "location",
                locationId.toString())
            .withDetail(serialNumber));
  }

  /**
   * A card reader to pick from.
   *
   * @param id Stripe's id for it
   * @param label what staff call it
   * @param deviceType the model, such as {@code stripe_s710}
   * @param serialNumber the number on its back
   * @param online whether it can take a payment now
   */
  public record ListedReader(
      String id, String label, String deviceType, String serialNumber, boolean online) {

    static ListedReader of(CardReader reader) {
      return new ListedReader(
          reader.id(), reader.label(), reader.deviceType(), reader.serialNumber(), reader.online());
    }
  }
}
