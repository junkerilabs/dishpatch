package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.BillingState;
import dev.manish.dishpatch.platform.SubscriptionStatus;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * An extra a restaurant has, or had, and how its billing stands (KAN-412). Billing is manual: an
 * operator records it. The row stays when the extra stops, so its setup fee is recorded once
 * however often it is turned on again.
 */
@Entity
@Table(name = "extra_subscriptions")
public class ExtraSubscription extends TenantOwnedEntity {

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Extra extra;

  @Column(updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private SubscriptionStatus status;

  private Instant trialEndsAt;

  private Instant paidThrough;

  private Instant billedFrom;

  private Instant canceledAt;

  @Column(nullable = false, updatable = false)
  private Currency currency;

  @Column(nullable = false)
  private BigDecimal monthlyPrice;

  @Column(nullable = false, updatable = false)
  private BigDecimal setupFee;

  private String note;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ExtraSubscription() {}

  /**
   * Turns an extra on for the first time, at what it costs now.
   *
   * @param extra the extra
   * @param locationId the location, or {@code null} for the whole restaurant
   * @param offer what it costs now
   * @param change what the operator asks for
   * @param now the current time
   * @throws IllegalArgumentException when it would not be on, or the price does not fit
   */
  public ExtraSubscription(
      Extra extra, UUID locationId, ExtraOffer.Terms offer, Change change, Instant now) {
    if (extra.perLocation() != (locationId != null)) {
      throw new IllegalArgumentException("The till and the kitchen screen belong to a location");
    }
    if (change.status() == SubscriptionStatus.PAUSED
        || change.status() == SubscriptionStatus.CANCELED) {
      throw new IllegalArgumentException("There is nothing to stop: it was never turned on");
    }
    this.extra = Objects.requireNonNull(extra, "extra");
    this.locationId = locationId;
    this.currency = offer.currency();
    this.monthlyPrice = offer.monthlyPrice();
    this.setupFee = offer.setupFee();
    apply(change, offer.trialDays(), now);
  }

  /**
   * Changes the status, dates, price and note.
   *
   * @param change what the operator asks for
   * @param trialDays how long a trial that starts now lasts, when the change does not say
   * @param now the current time
   * @throws IllegalArgumentException when the price does not fit the currency
   */
  public void change(Change change, int trialDays, Instant now) {
    apply(change, trialDays, now);
  }

  private void apply(Change change, int trialDays, Instant now) {
    if (change.monthlyPrice() != null) {
      this.monthlyPrice = CurrencyPolicy.price(change.monthlyPrice(), currency);
    }
    final Instant trialEnd = trialEnd(change, trialDays, now);
    final Instant paidEnd = paidEnd(change, now);
    this.billedFrom = billedFrom(change.status(), now);
    this.canceledAt =
        change.status() == SubscriptionStatus.CANCELED
            ? Objects.requireNonNullElse(canceledAt, now)
            : null;
    this.status = change.status();
    this.trialEndsAt = trialEnd;
    this.paidThrough = paidEnd;
    this.note = change.note();
  }

  /** When the months it is paid for began to count; an overdue or canceled extra keeps it. */
  private Instant billedFrom(SubscriptionStatus next, Instant now) {
    return switch (next) {
      case ACTIVE ->
          monthlyPrice.signum() == 0 ? null : Objects.requireNonNullElse(billedFrom, now);
      case PAST_DUE, CANCELED -> billedFrom;
      case TRIALING, PAUSED -> null;
    };
  }

  /** A trial that goes on keeps its end, so saving again never lengthens it. */
  private Instant trialEnd(Change change, int trialDays, Instant now) {
    if (change.status() != SubscriptionStatus.TRIALING || change.trialEndsAt() != null) {
      return change.trialEndsAt();
    }
    if (status == SubscriptionStatus.TRIALING && trialEndsAt != null) {
      return trialEndsAt;
    }
    return trialDays == 0 ? null : now.plus(Duration.ofDays(trialDays));
  }

  /**
   * An extra that is canceled runs to the end of the month the restaurant paid for. The operator
   * may name that day; without one it is the end of the period on record, or else of the month
   * counted from when billing began. What was not being paid for stops at once.
   */
  private Instant paidEnd(Change change, Instant now) {
    if (change.status() != SubscriptionStatus.CANCELED || change.paidThrough() != null) {
      return change.paidThrough();
    }
    if (status == SubscriptionStatus.TRIALING || status == SubscriptionStatus.PAUSED) {
      return null;
    }
    if (paidThrough != null || billedFrom == null) {
      return paidThrough;
    }
    // Counted from the first day each time, so a month that begins on the 31st ends on the last day
    // of a short month and on the 31st again after it.
    ZonedDateTime first = billedFrom.atZone(ZoneOffset.UTC);
    long months = ChronoUnit.MONTHS.between(first, now.atZone(ZoneOffset.UTC));
    while (!first.plusMonths(months).toInstant().isAfter(now)) {
      months++;
    }
    return first.plusMonths(months).toInstant();
  }

  /**
   * Whether the restaurant may use it. An overdue payment only warns; it stops when an operator
   * pauses it, when a trial ends, or at the end of the paid period once it is canceled.
   *
   * @param now the current time
   * @return true while it runs
   */
  public boolean runs(Instant now) {
    return switch (status) {
      case TRIALING -> trialEndsAt == null || now.isBefore(trialEndsAt);
      case ACTIVE, PAST_DUE -> true;
      case PAUSED -> false;
      case CANCELED -> paidThrough != null && now.isBefore(paidThrough);
    };
  }

  /**
   * What the billing means for the restaurant now.
   *
   * @param now the current time
   * @return the state and the warning, if there is one
   */
  public BillingState state(Instant now) {
    String the = "The " + extra.words();
    return BillingState.of(
        status,
        trialEndsAt,
        paidThrough,
        now,
        new BillingState.Warnings(
            "Payment for the %s is overdue. Contact support to keep it.".formatted(extra.words()),
            the + " is paused.",
            the
                + (runs(now)
                    ? " is canceled and stops when the paid period ends."
                    : " has been canceled."),
            "The free trial of the %s has ended. Contact support to keep it."
                .formatted(extra.words()),
            the + "'s paid period has ended. Contact support to renew."));
  }

  /**
   * The extra.
   *
   * @return which one
   */
  public Extra getExtra() {
    return extra;
  }

  /**
   * The location it belongs to.
   *
   * @return the location, or empty for the whole restaurant
   */
  public Optional<UUID> getLocationId() {
    return Optional.ofNullable(locationId);
  }

  /**
   * What the operator set last, with the dates and price that follow from it.
   *
   * @return the status, dates, price and note
   */
  public Change getBilling() {
    return new Change(status, trialEndsAt, paidThrough, monthlyPrice, note);
  }

  /**
   * When it was canceled.
   *
   * @return the time, or empty while it is not
   */
  public Optional<Instant> getCanceledAt() {
    return Optional.ofNullable(canceledAt);
  }

  /**
   * The currency of its price and setup fee, fixed when it was first turned on.
   *
   * @return the currency
   */
  public Currency getCurrency() {
    return currency;
  }

  /**
   * What was to be paid once, when it was first turned on.
   *
   * @return the setup fee
   */
  public BigDecimal getSetupFee() {
    return setupFee;
  }

  /**
   * A status, its dates, the price and a note.
   *
   * @param status where billing stands
   * @param trialEndsAt when a trial ends; none means it does not end
   * @param paidThrough when the paid period ends; none means it does not end
   * @param monthlyPrice the price of each month; in a change, none keeps the price
   * @param note the operator's note, up to 500 characters
   */
  public record Change(
      SubscriptionStatus status,
      Instant trialEndsAt,
      Instant paidThrough,
      BigDecimal monthlyPrice,
      String note) {

    /** The longest note kept. */
    public static final int MAX_NOTE_LENGTH = 500;

    /**
     * Checks the change.
     *
     * @throws IllegalArgumentException when the note is too long
     */
    public Change {
      Objects.requireNonNull(status, "status");
      note = note == null || note.isBlank() ? null : note.strip();
      if (note != null && note.length() > MAX_NOTE_LENGTH) {
        throw new IllegalArgumentException("A note has at most 500 characters");
      }
    }
  }
}
