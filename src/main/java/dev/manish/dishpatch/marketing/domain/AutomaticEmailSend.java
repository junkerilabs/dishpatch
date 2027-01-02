package dev.manish.dishpatch.marketing.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One automatic email to one guest for one occasion, from the day it is planned (KAN-515). The
 * database takes each occasion once, so nobody gets the same email twice.
 */
@Entity
@Table(name = "automatic_email_sends")
public class AutomaticEmailSend extends TenantOwnedEntity {

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private EmailKind kind;

  @Column(nullable = false)
  private String email;

  @Column(nullable = false, updatable = false)
  private String occasion;

  @Column(updatable = false)
  private LocalDate birthday;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Status status;

  @Column(nullable = false, updatable = false)
  private Instant plannedAt;

  private Instant sentAt;
  private UUID couponId;
  private String code;
  private String offer;
  private String offerRule;
  private Instant offerEnds;
  private Instant remindedAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected AutomaticEmailSend() {}

  /**
   * Plans an email.
   *
   * @param kind which email
   * @param guest who gets it, and for what
   * @param locationId the location it is from
   * @param now when
   */
  public AutomaticEmailSend(EmailKind kind, Guest guest, UUID locationId, Instant now) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.email = guest.email();
    this.occasion = guest.occasion();
    this.birthday = guest.birthday();
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.plannedAt = Objects.requireNonNull(now, "now");
    this.status = Status.PLANNED;
  }

  /**
   * Keeps the code that goes with the email, so that a second try sends the same one.
   *
   * @param gift the code and what it gives
   */
  public void give(GivenCode gift) {
    couponId = gift.couponId();
    code = gift.code();
    offer = gift.offer();
    offerRule = gift.rule();
    offerEnds = gift.ends();
  }

  /**
   * Notes that the email went out.
   *
   * @param now when
   */
  public void sent(Instant now) {
    status = Status.SENT;
    sentAt = Objects.requireNonNull(now, "now");
  }

  /** Notes that the email doesn't go out, since something changed after it was planned. */
  public void drop() {
    status = Status.DROPPED;
  }

  /**
   * Notes that the guest was reminded of the code.
   *
   * @param now when
   */
  public void reminded(Instant now) {
    remindedAt = Objects.requireNonNull(now, "now");
  }

  /**
   * Which email it is.
   *
   * @return the kind
   */
  public EmailKind getKind() {
    return kind;
  }

  /**
   * Who gets it.
   *
   * @return the address in lower case
   */
  public String getEmail() {
    return email;
  }

  /**
   * What it is for: the last order before a win-back, the year of a birthday, the first order or
   * the number of orders.
   *
   * @return the occasion
   */
  public String getOccasion() {
    return occasion;
  }

  /**
   * The birthday it is for, from which its code's days count.
   *
   * @return the day, or empty for any other email
   */
  public Optional<LocalDate> getBirthday() {
    return Optional.ofNullable(birthday);
  }

  /**
   * The location it is from.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Where it stands.
   *
   * @return the status
   */
  public Status getStatus() {
    return status;
  }

  /**
   * When the mail server took it.
   *
   * @return when, or empty while it didn't go out
   */
  public Optional<Instant> getSentAt() {
    return Optional.ofNullable(sentAt);
  }

  /**
   * The guest's code.
   *
   * @return the code and what it gives, or empty for an email without an offer
   */
  public Optional<GivenCode> gift() {
    return couponId == null
        ? Optional.empty()
        : Optional.of(new GivenCode(couponId, code, offer, offerRule, offerEnds));
  }

  /**
   * When the guest was reminded.
   *
   * @return when, or empty when they weren't
   */
  public Optional<Instant> getRemindedAt() {
    return Optional.ofNullable(remindedAt);
  }

  /** Where an email stands. */
  public enum Status {
    /** Its turn comes. */
    PLANNED,
    /** The mail server took it. */
    SENT,
    /** Something changed before it went out. */
    DROPPED
  }

  /**
   * A guest who gets an email.
   *
   * @param email their address in lower case
   * @param occasion what it is for
   * @param locationId where they ordered last, or {@code null} when they never did
   * @param birthday the birthday it is for, or {@code null} for any other email
   */
  public record Guest(
      String email, String occasion, @Nullable UUID locationId, @Nullable LocalDate birthday) {

    /** Leaves out who it is. */
    @Override
    public String toString() {
      return "Guest[occasion=%s]".formatted(occasion);
    }
  }

  /**
   * A guest's own code.
   *
   * @param couponId its coupon
   * @param code what they type
   * @param offer what they get, in words
   * @param rule what the order needs, in words, or {@code null} for nothing
   * @param ends when it stops working
   */
  public record GivenCode(
      UUID couponId, String code, String offer, @Nullable String rule, Instant ends) {}
}
