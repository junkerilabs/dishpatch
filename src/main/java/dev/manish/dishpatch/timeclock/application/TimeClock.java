package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.identity.StaffDirectory;
import dev.manish.dishpatch.identity.StaffDirectory.StaffPerson;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.timeclock.domain.PunchKind;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.TimePunch;
import dev.manish.dishpatch.timeclock.domain.TimePunch.Pressed;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryChangeRepository;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryRepository;
import dev.manish.dishpatch.timeclock.infrastructure.TimePunchRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The time clock on a till (KAN-495). With a connection a person presses it as themselves, after
 * their PIN, and the server gives the time. Without one the till keeps what was pressed and sends
 * it later by itself, with the time and the person it goes by, and the time sheet says so.
 *
 * <p>What comes late may come in any order, from more than one till. It is fitted in where it
 * belongs by its time. What fits nowhere is kept and shown to a manager, and changes no hours.
 */
@Service
public class TimeClock {

  /** The longest that a till keeps something before the server no longer believes its time. */
  static final Duration OLDEST_PUNCH = Duration.ofDays(31);

  /** How far around a time to look for the shift it belongs to. */
  private static final Duration AROUND = Duration.ofDays(3);

  /** Clocking in twice within this time, on two tills, is one person arriving once. */
  private static final Duration SAME_ARRIVAL = Duration.ofMinutes(15);

  private final TimeEntryRepository entries;
  private final TimePunchRepository punches;
  private final TimeEntryChangeRepository changes;
  private final WeekSettings settings;
  private final LocationProfiles locations;
  private final StaffDirectory people;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param entries the shifts
   * @param punches what people pressed
   * @param changes what managers corrected
   * @param settings how each location counts a week
   * @param locations gives a location's name and time zone
   * @param people who works where
   * @param clock the source of the current time
   */
  TimeClock(
      TimeEntryRepository entries,
      TimePunchRepository punches,
      TimeEntryChangeRepository changes,
      WeekSettings settings,
      LocationProfiles locations,
      StaffDirectory people,
      Clock clock) {
    this.entries = entries;
    this.punches = punches;
    this.changes = changes;
    this.settings = settings;
    this.locations = locations;
    this.people = people;
    this.clock = clock;
  }

  /**
   * A person's own clock: whether they are on, and their hours of this week and the last one.
   *
   * @param person the person, who entered their PIN on a till
   * @return what the till shows them
   */
  @Transactional(readOnly = true)
  public MyClock mine(StaffMember person) {
    LocationProfile location = settings.location(person, here(person));
    WeekRules rules = settings.of(location.id());
    Instant now = clock.instant();
    LocalDate thisWeek = rules.startOfWeek(LocalDate.ofInstant(now, location.timeZone()));
    LocalDate lastWeek = thisWeek.minusWeeks(1);
    List<TimeEntry> shifts =
        entries
            .findOfPerson(
                person.userId(),
                lastWeek.atStartOfDay(location.timeZone()).toInstant(),
                thisWeek.plusWeeks(1).atStartOfDay(location.timeZone()).toInstant())
            .stream()
            .filter(entry -> entry.getLocationId().equals(location.id()))
            .toList();
    Optional<TimeEntry> open = entries.findOpen(person.userId());
    return new MyClock(
        now,
        open.orElse(null),
        open.filter(entry -> !entry.getLocationId().equals(location.id()))
            .flatMap(entry -> locations.find(entry.getLocationId()))
            .map(LocationProfile::name)
            .orElse(null),
        rules,
        List.of(
            WorkWeek.of(thisWeek, shifts, location.timeZone(), rules, now),
            WorkWeek.of(lastWeek, shifts, location.timeZone(), rules, now)));
  }

  /**
   * Presses the clock as the person who entered their PIN. The same press sent again changes
   * nothing.
   *
   * @param person the person, on a till
   * @param tillPunchId the till's id for it
   * @param kind what they press
   * @param cashTips the cash tips they declare when they clock out, or null
   * @return their clock afterwards
   * @throws DomainException when it doesn't fit, such as with {@link
   *     TimeClockErrorCode#ALREADY_CLOCKED_IN}
   */
  @Transactional
  public MyClock press(
      StaffMember person, UUID tillPunchId, PunchKind kind, @Nullable BigDecimal cashTips) {
    if (!punches.existsByTillPunchId(tillPunchId)) {
      UUID here = here(person);
      settings.location(person, here);
      Instant now = clock.instant();
      UUID till = person.till().orElseThrow(TimeClock::onNoTill);
      Pressed pressed = new Pressed(tillPunchId, till, kind, now, now, false, cashTips);
      Optional<TimeEntry> open = entries.findOpen(person.userId());
      TimeEntry entry =
          kind == PunchKind.CLOCK_IN
              ? begin(open, here, person.userId(), now)
              : change(open.orElseThrow(TimeClock::notClockedIn), pressed);
      record(entry, pressed, true);
    }
    return mine(person);
  }

  /**
   * Takes in what a till kept while it had no connection. The same one sent again changes nothing.
   *
   * @param till the till, signed in as itself
   * @param sent what a person pressed there
   * @throws DomainException with {@link TimeClockErrorCode#NOT_ON_THE_TEAM}, {@link
   *     TimeClockErrorCode#PUNCH_TOO_OLD} or {@link TimeClockErrorCode#NOT_CLOCKED_IN} when it can
   *     never be taken, and with {@link PlatformErrorCode#STALE_VERSION} when it is worth sending
   *     again
   */
  @Transactional
  public void takeLate(StaffMember till, Kept sent) {
    if (punches.existsByTillPunchId(sent.id())) {
      return;
    }
    UUID here = here(till);
    Instant now = clock.instant();
    if (sent.at().isBefore(now.minus(OLDEST_PUNCH))) {
      throw new DomainException(
          TimeClockErrorCode.PUNCH_TOO_OLD,
          "That was more than %d days ago. A manager can add it to the time sheet."
              .formatted(OLDEST_PUNCH.toDays()));
    }
    // A till's clock may be a little ahead.
    Instant at = sent.at().isAfter(now) ? now : sent.at();
    Pressed pressed =
        new Pressed(sent.id(), till.userId(), sent.kind(), at, now, true, sent.cashTips());
    String name = nameAt(here, sent.userId());
    Fitted fitted = fit(new Shift(here, sent.userId(), name), sent.kind(), at);
    if (fitted.matched() && sent.cashTips() != null) {
      fitted.entry().declareCashTips(sent.cashTips());
    }
    if (!fitted.matched()) {
      fitted.entry().noteUnmatchedPunch();
    }
    record(fitted.entry(), pressed, fitted.matched());
  }

  private TimeEntry begin(Optional<TimeEntry> open, UUID locationId, UUID userId, Instant now) {
    open.ifPresent(before -> {
      if (before.covers(now)) {
        throw alreadyClockedIn();
      }
      leaveOpen(before);
    });
    String name = nameAt(locationId, userId);
    return UniqueConstraints.save(
        () -> entries.saveAndFlush(new Shift(locationId, userId, name).from(now)),
        "uq_time_entries_tenant_id_user_id_open",
        TimeClock::alreadyClockedIn);
  }

  private static TimeEntry change(TimeEntry entry, Pressed pressed) {
    PunchKind kind = pressed.kind();
    Instant now = pressed.at();
    switch (kind) {
      case CLOCK_OUT -> {
        entry.clockOut(now);
        if (pressed.cashTips() != null) {
          entry.declareCashTips(pressed.cashTips());
        }
      }
      case START_PAID_BREAK, START_UNPAID_BREAK -> {
        if (entry.isOnBreak()) {
          throw new DomainException(
              TimeClockErrorCode.ALREADY_ON_BREAK, "You are on a break already.");
        }
        entry.startBreak(kind == PunchKind.START_PAID_BREAK, now);
      }
      case END_BREAK -> {
        if (!entry.endBreak(now)) {
          throw new DomainException(TimeClockErrorCode.NOT_ON_BREAK, "You are not on a break.");
        }
      }
      default -> throw alreadyClockedIn();
    }
    return entry;
  }

  /** Finds the shift that something late belongs to, and changes it if it fits. */
  private Fitted fit(Shift shift, PunchKind kind, Instant at) {
    List<TimeEntry> around =
        entries.findOfPerson(shift.userId(), at.minus(AROUND), at.plus(AROUND));
    Optional<TimeEntry> before =
        around.stream()
            .filter(entry -> !entry.getStartedAt().isAfter(at))
            .reduce((earlier, later) -> later);
    return switch (kind) {
      case CLOCK_IN -> fitClockIn(shift, at, around, before);
      case CLOCK_OUT -> fitClockOut(shift, at, before);
      default -> fitBreak(kind, at, before.orElseThrow(TimeClock::notClockedIn));
    };
  }

  private Fitted fitClockIn(
      Shift shift, Instant at, List<TimeEntry> around, Optional<TimeEntry> before) {
    if (before.filter(entry -> entry.covers(at) && !entry.isLeftOpen()).isPresent()) {
      return new Fitted(before.get(), false);
    }
    Optional<TimeEntry> after =
        around.stream().filter(entry -> entry.getStartedAt().isAfter(at)).findFirst();
    Optional<TimeEntry> endedOnly =
        after
            .filter(entry -> entry.getClockedInAt().isEmpty())
            .filter(entry -> entry.getStartedAt().isBefore(at.plus(TimeEntry.LONGEST_SHIFT)));
    if (endedOnly.isPresent()) {
      endedOnly.get().clockIn(at);
      return new Fitted(endedOnly.get(), true);
    }
    Optional<TimeEntry> sameArrival =
        after
            .filter(entry -> !entry.getStartedAt().isAfter(at.plus(SAME_ARRIVAL)))
            .filter(entry -> entry.getLocationId().equals(shift.locationId()));
    if (sameArrival.isPresent()) {
      // The other till sent the later of the two first. A time that a manager set stays.
      if (!changes.existsByTimeEntryId(sameArrival.get().getId())) {
        sameArrival.get().clockIn(at);
      }
      return new Fitted(sameArrival.get(), false);
    }
    TimeEntry begun = shift.from(at);
    if (after.isPresent()) {
      begun.leaveOpen();
    } else {
      entries.findOpen(shift.userId()).ifPresent(this::leaveOpen);
    }
    return new Fitted(begun, true);
  }

  private static Fitted fitClockOut(Shift shift, Instant at, Optional<TimeEntry> before) {
    if (before.isEmpty() || before.get().getClockedOutAt().filter(at::isAfter).isPresent()) {
      return new Fitted(shift.until(at), true);
    }
    TimeEntry entry = before.get();
    boolean fits =
        entry.getClockedOutAt().isEmpty()
            && entry.getTimes().breaks().stream()
                .noneMatch(each ->
                    each.startedAt().isAfter(at)
                        || (each.endedAt() != null && each.endedAt().isAfter(at)));
    if (fits) {
      entry.clockOut(at);
    }
    return new Fitted(entry, fits);
  }

  private static Fitted fitBreak(PunchKind kind, Instant at, TimeEntry entry) {
    if (kind == PunchKind.END_BREAK) {
      return new Fitted(entry, entry.endBreak(at));
    }
    boolean free =
        entry.covers(at)
            && entry.getClockedOutAt().isEmpty()
            && entry.getTimes().breaks().stream()
                .noneMatch(each -> each.endedAt() == null || each.endedAt().isAfter(at));
    if (free) {
      entry.startBreak(kind == PunchKind.START_PAID_BREAK, at);
    }
    return new Fitted(entry, free);
  }

  /** Written at once: the database allows a person one open shift, and another one follows. */
  private void leaveOpen(TimeEntry entry) {
    entry.leaveOpen();
    entries.saveAndFlush(entry);
  }

  private void record(TimeEntry entry, Pressed pressed, boolean matched) {
    TimeEntry saved =
        UniqueConstraints.save(
            () -> entries.saveAndFlush(entry),
            "uq_time_entries_tenant_id_user_id_open",
            TimeClock::sendAgain);
    UniqueConstraints.save(
        () -> punches.saveAndFlush(new TimePunch(saved.getId(), pressed, matched)),
        "uq_time_punches_tenant_id_till_punch_id",
        TimeClock::sendAgain);
  }

  /** The person's name, also for one who left since they pressed the clock. */
  private String nameAt(UUID locationId, UUID userId) {
    return people
        .find(locationId, userId)
        .map(StaffPerson::name)
        .or(() ->
            entries
                .findFirstByUserIdAndLocationIdOrderByStartedAtDesc(userId, locationId)
                .map(TimeEntry::getPersonName))
        .orElseThrow(() ->
            new DomainException(
                TimeClockErrorCode.NOT_ON_THE_TEAM, "That person doesn't work here."));
  }

  /** A till, and whoever is on it, is at one location. */
  private static UUID here(StaffMember onTill) {
    return onTill.locationIds().stream().findFirst().orElseThrow(TimeClock::onNoTill);
  }

  private static DomainException onNoTill() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "You are on no paired till");
  }

  private static DomainException alreadyClockedIn() {
    return new DomainException(
        TimeClockErrorCode.ALREADY_CLOCKED_IN, "You are clocked in already.");
  }

  private static DomainException notClockedIn() {
    return new DomainException(TimeClockErrorCode.NOT_CLOCKED_IN, "You are not clocked in.");
  }

  private static DomainException sendAgain() {
    return new DomainException(
        PlatformErrorCode.STALE_VERSION, "Another till sent something just now. Send it again.");
  }

  /** Whose shift, and where. */
  private record Shift(UUID locationId, UUID userId, String name) {

    TimeEntry from(Instant in) {
      return new TimeEntry(locationId, userId, name, new ShiftTimes(in, null, List.of()));
    }

    TimeEntry until(Instant out) {
      return new TimeEntry(locationId, userId, name, new ShiftTimes(null, out, List.of()));
    }
  }

  /** Where something late went, and whether it changed the shift there. */
  private record Fitted(TimeEntry entry, boolean matched) {}

  /**
   * Something that a till kept while it had no connection.
   *
   * @param id the till's id for it, the same each time it is sent
   * @param userId who pressed it
   * @param kind what they pressed
   * @param at when, by the till's clock
   * @param cashTips the cash tips that somebody declares who clocks out, or null
   */
  public record Kept(
      UUID id, UUID userId, PunchKind kind, Instant at, @Nullable BigDecimal cashTips) {}

  /**
   * What a till shows a person about their own hours.
   *
   * @param now the server's time
   * @param open the shift they have not ended, or null
   * @param elsewhere the name of the location of that shift when it is not the till's, or null
   * @param rules which breaks the till offers, and how the week is counted
   * @param weeks their hours at the till's location, this week first and then the last one
   */
  public record MyClock(
      Instant now,
      @Nullable TimeEntry open,
      @Nullable String elsewhere,
      WeekRules rules,
      List<WorkWeek> weeks) {}
}
