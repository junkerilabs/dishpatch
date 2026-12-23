package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.GeocodedAddress;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.GeocodedAddressRepository;
import dev.manish.dishpatch.location.infrastructure.GoogleGeocoding;
import dev.manish.dishpatch.location.infrastructure.MapsProperties;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Finds where an address is. Answers are stored per restaurant, keyed by the normalized address, so
 * the same address costs one Google call per stored-answer lifetime, found or not.
 *
 * <p>Not transactional on purpose: the Google call must not hold a database connection, so the read
 * and the save each run in their own short transaction.
 */
public class Geocoder {

  private static final Pattern SPACES = Pattern.compile("\\s+");
  private static final int MAX_ADDRESS_LENGTH = 500;

  private final GeocodedAddressRepository stored;
  private final GoogleGeocoding google;
  private final GeocodeBudget budget;
  private final MapsProperties properties;
  private final Clock clock;

  /**
   * Creates the geocoder.
   *
   * @param stored the stored answers
   * @param google looks addresses up
   * @param budget the daily lookup budgets a Google call spends from
   * @param properties whether lookups are set up, and how long answers are kept
   * @param clock the source of the current time
   */
  public Geocoder(
      GeocodedAddressRepository stored,
      GoogleGeocoding google,
      GeocodeBudget budget,
      MapsProperties properties,
      Clock clock) {
    this.stored = stored;
    this.google = google;
    this.budget = budget;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Where an address is.
   *
   * @param address the address on one line
   * @return the coordinates, or empty when Google found no place for it
   * @throws DomainException with {@code MAPS_NOT_CONFIGURED} when no server key is set, {@code
   *     MAPS_BUDGET_EXHAUSTED} when today's lookup budget is spent, or {@code MAPS_UNAVAILABLE}
   *     when Google could not answer
   */
  public Optional<Coordinates> locate(String address) {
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
    reserveBudget(now);
    Optional<Coordinates> found;
    try {
      found = google.lookUp(key);
    } catch (GoogleGeocoding.MapsUnavailableException e) {
      throw new DomainException(LocationErrorCode.MAPS_UNAVAILABLE, e.getMessage());
    }
    store(row, key, found, now);
    return found;
  }

  /**
   * Spends one lookup from today's budgets. Two first lookups of a day can race to create the day's
   * row; the loser retries once against the row the winner made.
   */
  private void reserveBudget(Instant now) {
    LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
    String callerHash = callerHash();
    try {
      budget.reserve(day, callerHash);
    } catch (DataIntegrityViolationException firstOfTheDay) {
      budget.reserve(day, callerHash);
    }
  }

  /**
   * Who is asking, for the per-caller budget (KAN-266): the signed-in user when there is one, so
   * signing in does not reset the count by changing address, otherwise the client address Tomcat's
   * remote IP valve settled on, as the rate limits key on. Outside a request it is the system
   * itself. Only the SHA-256 hash is kept, never the address.
   */
  static String callerHash() {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    String who;
    if (caller != null && caller.isAuthenticated() && !"anonymousUser".equals(caller.getName())) {
      who = "user:" + caller.getName();
    } else if (RequestContextHolder.getRequestAttributes()
        instanceof ServletRequestAttributes attributes) {
      who = "ip:" + attributes.getRequest().getRemoteAddr();
    } else {
      who = "system";
    }
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(who.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform must provide SHA-256.
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }

  private void store(
      Optional<GeocodedAddress> row, String key, Optional<Coordinates> found, Instant now) {
    GeocodedAddress answer;
    if (row.isPresent()) {
      answer = row.get();
      answer.refresh(found, now);
    } else {
      answer = new GeocodedAddress(key, found, now);
    }
    try {
      stored.saveAndFlush(answer);
    } catch (DataIntegrityViolationException | ObjectOptimisticLockingFailureException e) {
      // Another request stored the same address at the same moment; its answer is as good.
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
