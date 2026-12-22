package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.MonthDay;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * A signed-in customer in the loyalty program, made a member on their first earn or redemption.
 *
 * <p>The balance, lifetime points, last activity and points owed belong to the ledger: conditional
 * statements change them in the same transaction as each ledger row, so the entity only reads them
 * and saving a member loaded earlier can never undo a posting made since. They are as of when the
 * member was loaded.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_members")
public class LoyaltyMember extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(insertable = false, updatable = false)
  private int balance; // skipcq: JAVA-E1065 read from the column by Hibernate

  @Column(insertable = false, updatable = false)
  private int lifetimePoints; // skipcq: JAVA-E1065 read from the column by Hibernate

  @Column(insertable = false, updatable = false)
  private Instant lastActivityAt; // skipcq: JAVA-E1065 read from the column by Hibernate

  @Column(insertable = false, updatable = false)
  private int pointsOwed; // skipcq: JAVA-E1065 read from the column by Hibernate

  // Set by the tier refresh and staff overrides (KAN-127); left_at by opting out (KAN-125).
  private UUID tierId; // skipcq: JAVA-E1065 read from the column by Hibernate

  private UUID tierOverrideId;
  private Instant tierOverrideUntil;
  private Instant leftAt;

  // Set by the member (KAN-132); month and day only.
  private Short birthMonth;
  private Short birthDay;
  private Instant birthdaySetAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltyMember() {}

  /**
   * The user who is the member.
   *
   * @return the user's id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The points the member can spend: the sum of their ledger rows.
   *
   * @return the balance, zero or more
   */
  public int getBalance() {
    return balance;
  }

  /**
   * The points the member has earned all time, less reversed earns.
   *
   * @return the lifetime points, zero or more
   */
  public int getLifetimePoints() {
    return lifetimePoints;
  }

  /**
   * The points the member owes: what refunds took back after the member had spent them (BR-015).
   * The balance never goes below zero; the member's next earnings pay these back first.
   *
   * @return the points owed, zero or more
   */
  public int getPointsOwed() {
    return pointsOwed;
  }

  /**
   * When the member last earned, redeemed or was given points: the start of the expiry clock.
   *
   * @return the time, or empty when there was no activity yet
   */
  public Optional<Instant> getLastActivityAt() {
    return Optional.ofNullable(lastActivityAt);
  }

  /**
   * The tier the member's qualifying points reach.
   *
   * @return the tier's id, or empty for none
   */
  public Optional<UUID> getTierId() {
    return Optional.ofNullable(tierId);
  }

  /**
   * The tier staff set for the member, which wins while it lasts (see {@link Tier#inForce}).
   *
   * @return the tier's id, or empty for none
   */
  public Optional<UUID> getTierOverrideId() {
    return Optional.ofNullable(tierOverrideId);
  }

  /**
   * When the tier set by staff ends.
   *
   * @return the end, or empty for an override until cleared, or no override
   */
  public Optional<Instant> getTierOverrideUntil() {
    return Optional.ofNullable(tierOverrideUntil);
  }

  /**
   * Whether the member has opted out: they keep their balance and history but earn and redeem
   * nothing until they join again.
   *
   * @return true while opted out
   */
  public boolean hasLeft() {
    return leftAt != null;
  }

  /**
   * When the member opted out.
   *
   * @return the time, or empty while they are in the program
   */
  public Optional<Instant> getLeftAt() {
    return Optional.ofNullable(leftAt);
  }

  /**
   * The optimistic-lock version, which a staff change must name in {@code If-Match}. The tier
   * refresh moves it too, so a change saved from an older read fails.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Puts the member in a tier staff chose, in force until the given time or until cleared, whatever
   * their points reach (KAN-127). The caller checks that the tier can be reached and that the end
   * is in the future.
   *
   * @param tierId the tier
   * @param until when it ends, or {@code null} for until cleared
   */
  public void overrideTier(UUID tierId, Instant until) {
    tierOverrideId = Objects.requireNonNull(tierId, "tierId");
    tierOverrideUntil = until;
  }

  /**
   * Clears a tier staff set, so the member is back in the tier their points reach.
   *
   * @return true when there was one to clear
   */
  public boolean clearTierOverride() {
    if (tierOverrideId == null) {
      return false;
    }
    tierOverrideId = null;
    tierOverrideUntil = null;
    return true;
  }

  /**
   * Opts the member out: they keep their balance and history but earn and redeem nothing until they
   * join again. Leaving twice keeps the first time.
   *
   * @param now the time of the change
   * @return true when the member was in the program and is now out
   */
  public boolean leave(Instant now) {
    if (leftAt != null) {
      return false;
    }
    leftAt = now;
    return true;
  }

  /**
   * Brings a member who opted out back into the program.
   *
   * @return true when the member had left and is now back
   */
  public boolean rejoin() {
    if (leftAt == null) {
      return false;
    }
    leftAt = null;
    return true;
  }

  /**
   * The member's birthday, for birthday campaigns.
   *
   * @return the month and day, or empty when the member has not given one
   */
  public Optional<MonthDay> getBirthday() {
    return birthMonth == null ? Optional.empty() : Optional.of(MonthDay.of(birthMonth, birthDay));
  }

  /**
   * When the member last changed their birthday.
   *
   * @return the time, or empty when they have not given one
   */
  public Optional<Instant> getBirthdaySetAt() {
    return Optional.ofNullable(birthdaySetAt);
  }

  /**
   * Sets the member's birthday. The time it was set moves only when it changes, so the nightly job
   * can skip a birthday set in the last day.
   *
   * @param monthDay the month and day
   * @param now the time of the change
   * @return true when the birthday changed
   */
  public boolean setBirthday(MonthDay monthDay, Instant now) {
    Objects.requireNonNull(monthDay, "monthDay");
    if (getBirthday().filter(monthDay::equals).isPresent()) {
      return false;
    }
    birthMonth = (short) monthDay.getMonthValue();
    birthDay = (short) monthDay.getDayOfMonth();
    birthdaySetAt = Objects.requireNonNull(now, "now");
    return true;
  }
}
