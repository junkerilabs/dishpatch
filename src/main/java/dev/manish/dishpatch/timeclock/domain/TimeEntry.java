package dev.manish.dishpatch.timeclock.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes.BreakTimes;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.OptimisticLock;
import org.jspecify.annotations.Nullable;

/**
 * One shift of one person, from clocking in to clocking out (KAN-495). A time that nobody pressed
 * stays empty until a manager fills it in: it is shown, never guessed.
 */
@Entity
@Table(name = "time_entries")
public class TimeEntry extends TenantOwnedEntity {

  /**
   * After this long without clocking out, a person has most likely gone home and forgotten it. The
   * till then lets them begin a new shift, and the time sheet asks a manager.
   */
  public static final Duration LONGEST_SHIFT = Duration.ofHours(16);

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String personName;

  private Instant clockedInAt;

  private Instant clockedOutAt;

  @Column(nullable = false)
  private Instant startedAt;

  @Column(nullable = false)
  private boolean leftOpen;

  @Column(nullable = false)
  private boolean unmatchedPunch;

  private Instant removedAt;

  private BigDecimal cashTips;

  @OneToMany(cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
  @JoinColumn(name = "time_entry_id", nullable = false, updatable = false)
  @BatchSize(size = 100)
  // A shift is never read without its breaks: its hours depend on them.
  // Breaks live in their own table, so without this a change to them alone would not raise the
  // version that If-Match checks.
  @OptimisticLock(excluded = false)
  private List<TimeBreak> breaks = new ArrayList<>();

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected TimeEntry() {}

  /**
   * A shift.
   *
   * @param locationId where the person works
   * @param userId who works
   * @param personName their name now
   * @param times its times, of which at least the beginning or the end is known
   */
  public TimeEntry(UUID locationId, UUID userId, String personName, ShiftTimes times) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.userId = Objects.requireNonNull(userId, "userId");
    this.personName = Objects.requireNonNull(personName, "personName");
    set(times);
  }

  /**
   * Replaces all of the shift's times, as a manager does.
   *
   * @param times the right times
   */
  public void correct(ShiftTimes times) {
    set(times);
    leftOpen = false;
    unmatchedPunch = false;
  }

  /**
   * Takes the shift off the time sheet. It stays readable.
   *
   * @param when the time
   */
  public void remove(Instant when) {
    removedAt = Objects.requireNonNull(when, "when");
  }

  /** The person began another shift without ending this one. */
  public void leaveOpen() {
    leftOpen = clockedOutAt == null;
  }

  /** A till sent something late that fits nothing in the shift, so a manager has to look. */
  public void noteUnmatchedPunch() {
    unmatchedPunch = true;
  }

  /**
   * Fills in when the person began, for a shift of which a till knew only the end.
   *
   * @param when the time
   */
  public void clockIn(Instant when) {
    clockedInAt = Objects.requireNonNull(when, "when");
    startedAt = clockedInAt;
  }

  /**
   * Ends the shift, and a break that is still on.
   *
   * @param when the time
   */
  public void clockOut(Instant when) {
    clockedOutAt = Objects.requireNonNull(when, "when");
    leftOpen = false;
    breakOn().ifPresent(now -> now.end(when));
  }

  /**
   * Notes the cash tips that the person got in the shift, as they say (KAN-509).
   *
   * @param tips the amount, zero for none
   */
  public void declareCashTips(BigDecimal tips) {
    cashTips = Objects.requireNonNull(tips, "tips");
  }

  /**
   * Begins a break.
   *
   * @param paid whether it counts as work
   * @param when the time
   */
  public void startBreak(boolean paid, Instant when) {
    breaks.add(new TimeBreak(new BreakTimes(paid, when, null)));
  }

  /**
   * Ends the break that began by then.
   *
   * @param when the time
   * @return false when none was on
   */
  public boolean endBreak(Instant when) {
    Optional<TimeBreak> on = breakOn().filter(now -> now.startedBy(when));
    on.ifPresent(now -> now.end(when));
    return on.isPresent();
  }

  /**
   * Whether the person is on a break.
   *
   * @return true during one
   */
  public boolean isOnBreak() {
    return breakOn().isPresent();
  }

  /**
   * Whether the person was at work at a time, as far as is known.
   *
   * @param when the time
   * @return true inside the shift; for one without an end, until the longest shift is over
   */
  public boolean covers(Instant when) {
    return clockedInAt != null
        && !when.isBefore(clockedInAt)
        && when.isBefore(clockedOutAt == null ? clockedInAt.plus(LONGEST_SHIFT) : clockedOutAt);
  }

  /**
   * Where the shift stands.
   *
   * @param now the time
   * @return the state
   */
  public State state(Instant now) {
    if (removedAt != null) {
      return State.REMOVED;
    }
    if (clockedOutAt != null) {
      return clockedInAt == null ? State.NO_CLOCK_IN : State.FINISHED;
    }
    return leftOpen || (!covers(now) && now.isAfter(clockedInAt))
        ? State.NO_CLOCK_OUT
        : State.WORKING;
  }

  /**
   * What a manager should look at.
   *
   * @param now the time
   * @return the problems; none for a removed shift
   */
  public Set<Problem> problems(Instant now) {
    Set<Problem> problems = EnumSet.noneOf(Problem.class);
    switch (state(now)) {
      case NO_CLOCK_IN -> problems.add(Problem.NO_CLOCK_IN);
      case NO_CLOCK_OUT -> problems.add(Problem.NO_CLOCK_OUT);
      case FINISHED -> {
        if (Duration.between(clockedInAt, clockedOutAt).compareTo(LONGEST_SHIFT) > 0) {
          problems.add(Problem.LONG_SHIFT);
        }
      }
      case REMOVED -> {
        return Set.of();
      }
      default -> {
        // Nothing is wrong while somebody works.
      }
    }
    if (unmatchedPunch) {
      problems.add(Problem.UNMATCHED_PUNCH);
    }
    return Set.copyOf(problems);
  }

  /**
   * The shift's times.
   *
   * @return a copy
   */
  public ShiftTimes getTimes() {
    return new ShiftTimes(
        clockedInAt, clockedOutAt, breaks.stream().map(TimeBreak::times).toList(), cashTips);
  }

  /**
   * Where the person works.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Who works.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The person's name when the shift was first recorded.
   *
   * @return the name
   */
  public String getPersonName() {
    return personName;
  }

  /**
   * When the person clocked in.
   *
   * @return the time, or empty when nobody knows
   */
  public Optional<Instant> getClockedInAt() {
    return Optional.ofNullable(clockedInAt);
  }

  /**
   * When the person clocked out.
   *
   * @return the time, or empty while they work or when nobody knows
   */
  public Optional<Instant> getClockedOutAt() {
    return Optional.ofNullable(clockedOutAt);
  }

  /**
   * The time that says on which day and in which week the shift counts.
   *
   * @return when it began, or ended where the beginning is missing
   */
  public Instant getStartedAt() {
    return startedAt;
  }

  /**
   * Whether the person never ended this shift and began another.
   *
   * @return true for such a shift
   */
  public boolean isLeftOpen() {
    return leftOpen;
  }

  /**
   * Whether a manager took the shift off the time sheet.
   *
   * @return true for a removed shift
   */
  public boolean isRemoved() {
    return removedAt != null;
  }

  /**
   * The version, for a conditional change.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  private void set(ShiftTimes times) {
    clockedInAt = times.clockedInAt();
    clockedOutAt = times.clockedOutAt();
    cashTips = times.cashTips();
    startedAt = Objects.requireNonNull(first(clockedInAt, clockedOutAt), "a shift needs a time");
    Set<BreakTimes> wanted = new HashSet<>(times.breaks());
    breaks.removeIf(now -> !wanted.remove(now.times()));
    wanted.stream().map(TimeBreak::new).forEach(breaks::add);
  }

  private Optional<TimeBreak> breakOn() {
    return breaks.stream().filter(TimeBreak::isOn).findFirst();
  }

  private static @Nullable Instant first(@Nullable Instant one, @Nullable Instant other) {
    return one == null ? other : one;
  }

  /** Where a shift stands. */
  public enum State {
    /** The person is at work, on a break or not. */
    WORKING,
    /** It has a beginning and an end. */
    FINISHED,
    /** The person never clocked out. */
    NO_CLOCK_OUT,
    /** The person clocked out, and nothing says when they began. */
    NO_CLOCK_IN,
    /** A manager took it off the time sheet. */
    REMOVED
  }

  /** What a manager should look at in a shift. */
  public enum Problem {
    /** The person never clocked out. Its hours count once a manager fills in the time. */
    NO_CLOCK_OUT,
    /** Nothing says when the person began. Its hours count once a manager fills in the time. */
    NO_CLOCK_IN,
    /** It is longer than a person most likely works at once. */
    LONG_SHIFT,
    /** A till sent something later that doesn't fit, such as clocking in twice on two tills. */
    UNMATCHED_PUNCH
  }
}
