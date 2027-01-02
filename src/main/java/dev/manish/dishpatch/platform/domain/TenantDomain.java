package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.net.IDN;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A host name a tenant's customer storefront is served on. A request to that host names the tenant
 * without the {@code X-Tenant} header.
 *
 * <p>The row is found by its domain before any tenant is known, so it is not filtered by tenant. A
 * domain routes requests only once the tenant has proved control of it with a DNS TXT record
 * holding its verification token (KAN-158), and only as long as that record stays ({@link
 * #recordNotFound}).
 */
@Entity
@GlobalEntity("read to resolve a request by its host before any tenant is bound")
@Table(name = "tenant_domains")
public class TenantDomain extends AuditedEntity {

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "tenant_id", nullable = false, updatable = false)
  private Tenant tenant;

  /** The most domains one tenant may have. */
  public static final int MAX_PER_TENANT = 20;

  /** The DNS name, under the domain, that holds the verification record. */
  public static final String RECORD_PREFIX = "_dishpatch-verification.";

  /** What the verification record's text starts with, before the token. */
  public static final String RECORD_VALUE_PREFIX = "dishpatch-verification=";

  private static final Pattern HOST_NAME =
      Pattern.compile(
          "^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)++[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$");
  private static final Pattern WHITESPACE_AND_QUOTES = Pattern.compile("[\\s\"]");

  /** The longest domain whose verification record name still fits DNS's 253-character limit. */
  private static final int MAX_LENGTH = 253 - RECORD_PREFIX.length();

  private static final SecureRandom RANDOM = new SecureRandom();

  @Column(nullable = false, updatable = false)
  private String domain;

  @Column(nullable = false, updatable = false)
  private String verificationToken;

  private Instant verifiedAt;

  /** When the verification record was last found, or null while it never was. */
  private Instant recordSeenAt;

  /** When a record that used to be there was first found gone, or null while it is there. */
  private Instant recordMissingSince;

  /** For Hibernate, which creates instances when it loads rows. */
  protected TenantDomain() {}

  /**
   * Registers a host name for a tenant.
   *
   * @param tenant the tenant the host serves
   * @param domain the host name, in any case; it is stored in lower case
   */
  public TenantDomain(Tenant tenant, String domain) {
    this.tenant = Objects.requireNonNull(tenant, "tenant");
    this.domain = normalize(domain);
    byte[] token = new byte[16];
    RANDOM.nextBytes(token);
    this.verificationToken = HexFormat.of().formatHex(token);
  }

  /**
   * The ASCII form a domain an operator typed is stored in. International names are converted to
   * their {@code xn--} form, so {@code café.example} and {@code xn--caf-dma.example} are the same
   * host.
   *
   * @param domain a host name as an operator typed it
   * @return the host name in lower-case ASCII, without a trailing dot, or empty when it is not a
   *     valid host name of at least two labels
   */
  public static Optional<String> canonical(String domain) {
    String trimmed = Objects.requireNonNull(domain, "domain").strip();
    if (trimmed.endsWith(".")) {
      trimmed = trimmed.substring(0, trimmed.length() - 1);
    }
    try {
      String ascii = IDN.toASCII(trimmed, IDN.USE_STD3_ASCII_RULES).toLowerCase(Locale.ROOT);
      return ascii.length() <= MAX_LENGTH && HOST_NAME.matcher(ascii).matches()
          ? Optional.of(ascii)
          : Optional.empty();
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /**
   * Records that the tenant proved control of the domain, so it routes requests from now on.
   *
   * @param at when the record was found
   */
  public void markVerified(Instant at) {
    if (verifiedAt == null) {
      verifiedAt = Objects.requireNonNull(at, "at");
    }
    recordSeenAt = Objects.requireNonNull(at, "at");
    recordMissingSince = null;
  }

  /**
   * Records that a later check did not find the verification record.
   *
   * <p>A record that was never seen, because the domain was added before records were asked for,
   * changes nothing: the restaurant is only told to publish it. One that used to be there means
   * that the domain may have a new owner. Links in emails stop using it at once ({@link
   * #getRecordMissingSince()}), and once it has been gone for the grace period the domain is no
   * longer verified and routes nothing until it is verified again.
   *
   * @param at when the record was not found
   * @param grace how long a record may be gone
   * @return what the check changed
   */
  public RecordLoss recordNotFound(Instant at, Duration grace) {
    if (recordSeenAt == null) {
      return RecordLoss.NEVER_SEEN;
    }
    if (recordMissingSince == null) {
      recordMissingSince = Objects.requireNonNull(at, "at");
      return RecordLoss.JUST_MISSING;
    }
    if (at.isBefore(recordMissingSince.plus(grace))) {
      return RecordLoss.STILL_MISSING;
    }
    verifiedAt = null;
    return RecordLoss.UNVERIFIED;
  }

  /** What a check that found no verification record means for the domain. */
  public enum RecordLoss {
    /** The record was never found, so nothing changed. */
    NEVER_SEEN,
    /** The record was there before and is gone since this check. */
    JUST_MISSING,
    /** The record is still gone, for less than the grace period. */
    STILL_MISSING,
    /** The record was gone for the whole grace period, so the domain is no longer verified. */
    UNVERIFIED
  }

  /**
   * Whether a DNS TXT record's text proves control of this domain. DNS providers may split a record
   * into several strings, which come back separated by spaces and sometimes quoted; the expected
   * text has neither, so both are ignored.
   *
   * @param text one TXT record's text
   * @return whether it holds this domain's verification token
   */
  public boolean isProvedBy(String text) {
    return WHITESPACE_AND_QUOTES.matcher(text).replaceAll("").equals(getRecordValue());
  }

  /**
   * The DNS name the verification record goes under.
   *
   * @return the record's name
   */
  public String getRecordName() {
    return "%s%s".formatted(RECORD_PREFIX, domain);
  }

  /**
   * The text the verification record must hold.
   *
   * @return the record's text
   */
  public String getRecordValue() {
    return "%s%s".formatted(RECORD_VALUE_PREFIX, verificationToken);
  }

  /**
   * When the tenant proved control of the domain.
   *
   * @return the moment, or empty while the domain is unverified and routes nothing
   */
  public Optional<Instant> getVerifiedAt() {
    return Optional.ofNullable(verifiedAt);
  }

  /**
   * When the verification record was last found.
   *
   * @return the moment, or empty while it never was
   */
  public Optional<Instant> getRecordSeenAt() {
    return Optional.ofNullable(recordSeenAt);
  }

  /**
   * Since when a verification record that used to be there is gone.
   *
   * @return the moment of the first check without it, or empty while the record is there
   */
  public Optional<Instant> getRecordMissingSince() {
    return Optional.ofNullable(recordMissingSince);
  }

  /**
   * The form host names are stored and looked up in. DNS names are case-insensitive, so {@code
   * Pasta.Example.com} and {@code pasta.example.com} are the same host.
   *
   * @param domain a host name as written by a person or sent in a {@code Host} header
   * @return the host name without surrounding spaces, in lower case
   */
  public static String normalize(String domain) {
    return Objects.requireNonNull(domain, "domain").strip().toLowerCase(Locale.ROOT);
  }

  /**
   * The tenant this host serves.
   *
   * @return the tenant, loaded when first read unless the query fetched it
   */
  public Tenant getTenant() {
    return tenant;
  }

  /**
   * The host name.
   *
   * @return the host name in lower case
   */
  public String getDomain() {
    return domain;
  }
}
