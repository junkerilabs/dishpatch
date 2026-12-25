package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.GeocodedAddress;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodedAddressRepository;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ClientAddress;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Finds where an address is. Answers are stored per restaurant, keyed by the normalized address, so
 * the same address costs one Google call per stored-answer lifetime, found or not.
 *
 * <p>Not transactional on purpose: the Google call must not hold a database connection, so the read
 * and the save each run in their own short transaction.
 */
public class Geocoder {

  private static final Logger LOG = LoggerFactory.getLogger(Geocoder.class);

  private static final Pattern SPACES = Pattern.compile("\\s+");
  private static final int MAX_ADDRESS_LENGTH = 500;

  private final GeocodedAddressRepository stored;
  private final GoogleGeocoding google;
  private final GeocodeBudget budget;
  private final MapsProperties properties;
  private final Clock clock;
  private final TransactionTemplate ownTransaction;

  /**
   * Creates the geocoder.
   *
   * @param stored the stored answers
   * @param google looks addresses up
   * @param budget the public delivery check's daily lookup budgets
   * @param properties whether lookups are set up, and how long answers are kept
   * @param clock the source of the current time
   * @param transactionManager stores each answer in its own transaction
   */
  public Geocoder(
      GeocodedAddressRepository stored,
      GoogleGeocoding google,
      GeocodeBudget budget,
      MapsProperties properties,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.stored = stored;
    this.google = google;
    this.budget = budget;
    this.properties = properties;
    this.clock = clock;
    this.ownTransaction = new TransactionTemplate(transactionManager);
    this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Where an address is, for checkout and staff: neither the restaurant's budget nor the platform's
   * refuses it, only the budget of the one client address asking (KAN-167).
   *
   * @param address the address on one line
   * @return the coordinates, or empty when Google found no place for it
   * @throws DomainException with {@code MAPS_NOT_CONFIGURED} when no server key is set, {@code
   *     MAPS_BUDGET_EXHAUSTED} when this client caused too many lookups today, or {@code
   *     MAPS_UNAVAILABLE} when Google could not answer
   */
  public Optional<Coordinates> locate(String address) {
    return find(address, false);
  }

  /**
   * Where an address is, for the public delivery check: a Google call spends from the current
   * restaurant's and the platform's daily budgets (KAN-266).
   *
   * @param address the address on one line
   * @return the coordinates, or empty when Google found no place for it
   * @throws DomainException with {@code MAPS_NOT_CONFIGURED} when no server key is set, {@code
   *     MAPS_BUDGET_EXHAUSTED} when today's budget is spent, or {@code MAPS_UNAVAILABLE} when
   *     Google could not answer
   */
  public Optional<Coordinates> locateWithinBudget(String address) {
    return find(address, true);
  }

  private Optional<Coordinates> find(String address, boolean budgeted) {
    if (!properties.canGeocode()) {
      throw new DomainException(
          LocationErrorCode.MAPS_NOT_CONFIGURED, "No Google Maps server key is configured");
    }
    String key = normalize(address);
    Instant now = clock.instant();
    Optional<GeocodedAddress> row = stored.findByNormalizedAddress(key);
    if (row.isPresent() && row.get().isFresh(now, properties.storedAnswerLifetime())) {
      return row.get().getCoordinates();
    }
    // Only a real Google call spends budget; a fresh stored answer above is free (KAN-266).
    Optional<String> client = ClientAddress.current();
    client.ifPresent(budget::spendForClient);
    UUID tenant = budgeted ? TenantContext.require() : null;
    if (budgeted) {
      try {
        budget.spend(tenant);
      } catch (DomainException refused) {
        // No lookup follows, so the visitor keeps theirs for another restaurant's checkout.
        client.ifPresent(budget::giveBackToClient);
        throw refused;
      }
    }
    Optional<Coordinates> found;
    try {
      found = google.lookUp(key);
    } catch (GoogleGeocoding.MapsUnavailableException e) {
      // Google did not answer, so the lookup is given back and an outage cannot use up the day.
      client.ifPresent(budget::giveBackToClient);
      if (budgeted) {
        budget.giveBack(tenant);
      }
      throw new DomainException(LocationErrorCode.MAPS_UNAVAILABLE, e.getMessage());
    }
    store(key, found, now);
    return found;
  }

  /**
   * Keeps an answer in a transaction of its own, even inside a checkout's (KAN-328): a checkout
   * that is refused later keeps the answer it paid for, and two checkouts storing one address at
   * once cannot fail each other.
   */
  private void store(String key, Optional<Coordinates> found, Instant now) {
    try {
      ownTransaction.executeWithoutResult(status -> {
        GeocodedAddress answer =
            stored
                .findByNormalizedAddress(key)
                .orElseGet(() -> new GeocodedAddress(key, found, now));
        answer.refresh(found, now);
        stored.saveAndFlush(answer);
      });
    } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException e) {
      // Another request stored the same address at the same moment; its answer is as good.
    } catch (TransactionException e) {
      // The answer is known even when it can't be kept, such as while every connection is in use.
      LOG.warn("A looked-up address could not be stored; the next request looks it up again", e);
    }
  }

  /**
   * The form an address is stored and looked up in: Unicode-normalized, lower case, with runs of
   * white space made single spaces.
   *
   * @param address the address as typed
   * @return the normalized address
   * @throws IllegalArgumentException when it is blank or longer than 500 characters
   */
  static String normalize(String address) {
    String normalized =
        SPACES
            .matcher(Normalizer.normalize(address, Normalizer.Form.NFKC))
            .replaceAll(" ")
            .strip()
            .toLowerCase(Locale.ROOT);
    if (normalized.isEmpty() || normalized.length() > MAX_ADDRESS_LENGTH) {
      throw new IllegalArgumentException("An address must have 1 to 500 characters");
    }
    return normalized;
  }
}
