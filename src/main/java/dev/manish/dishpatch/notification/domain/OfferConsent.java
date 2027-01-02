package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Whether the person at an address agreed to the restaurant's offers by email (KAN-514), with or
 * without an account. It starts with a yes; nobody without a row ever agreed.
 */
@Entity
@Table(name = "offer_consents")
public class OfferConsent extends TenantOwnedEntity {

  @Column(nullable = false)
  private String email;

  @Column(nullable = false)
  private boolean agreed;

  @Column(nullable = false)
  private Instant agreedAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Place agreedVia;

  private Instant stoppedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected OfferConsent() {}

  /**
   * A first yes.
   *
   * @param email the address, in any case
   * @param via where it was given
   * @param now when
   */
  public OfferConsent(String email, Place via, Instant now) {
    this.email = normal(email);
    sayYes(via, now);
  }

  /**
   * An address as it is kept.
   *
   * @param email the address, in any case
   * @return the address in lower case without spaces around it
   */
  public static String normal(String email) {
    return email.strip().toLowerCase(Locale.ROOT);
  }

  /**
   * Agrees to offers. Agreeing again while it stands keeps the first date and place.
   *
   * @param via where the yes was given
   * @param now when
   */
  public void agree(Place via, Instant now) {
    if (!agreed) {
      sayYes(via, now);
    }
  }

  private void sayYes(Place via, Instant now) {
    agreed = true;
    agreedVia = Objects.requireNonNull(via, "via");
    agreedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * Stops the offers. Stopping again keeps the first date.
   *
   * @param now when
   */
  public void stop(Instant now) {
    if (agreed) {
      agreed = false;
      stoppedAt = Objects.requireNonNull(now, "now");
    }
  }

  /**
   * Follows a person to the new address of their account.
   *
   * @param to the new address
   */
  public void moveTo(String to) {
    email = normal(to);
  }

  /**
   * Whether offers may be sent.
   *
   * @return true while the yes stands
   */
  public boolean isAgreed() {
    return agreed;
  }

  /**
   * The latest yes.
   *
   * @return when it was given
   */
  public Instant getAgreedAt() {
    return agreedAt;
  }

  /**
   * Where the latest yes was given.
   *
   * @return the place
   */
  public Place getAgreedVia() {
    return agreedVia;
  }

  /**
   * The latest no.
   *
   * @return when, or empty when they never stopped
   */
  public Optional<Instant> getStoppedAt() {
    return Optional.ofNullable(stoppedAt);
  }

  /** Where somebody agreed. */
  public enum Place {
    /** The box at checkout. */
    CHECKOUT,
    /** The switch in their account. */
    ACCOUNT,
    /** The page behind an offer's stop link, for somebody who stopped by mistake. */
    EMAIL_LINK
  }
}
