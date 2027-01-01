package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.identity.StaffDirectory;
import dev.manish.dishpatch.identity.StaffDirectory.StaffPerson;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.timeclock.application.TimeSheets.Detail;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange.By;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryChangeRepository;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Corrections of the time sheet by a manager or an owner, each with a reason. The times before stay
 * on record with who changed them. A manager's own shifts are for another manager or an owner.
 */
@Service
public class TimeCorrections {

  /** The longest shift that somebody can enter. */
  static final Duration LONGEST = Duration.ofHours(24);

  private final TimeEntryRepository entries;
  private final TimeEntryChangeRepository changes;
  private final TimeSheets sheets;
  private final WeekSettings settings;
  private final StaffDirectory people;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param entries the shifts
   * @param changes keeps the corrections
   * @param sheets finds a shift and reads it back
   * @param settings finds a location
   * @param people who works where
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  TimeCorrections(
      TimeEntryRepository entries,
      TimeEntryChangeRepository changes,
      TimeSheets sheets,
      WeekSettings settings,
      StaffDirectory people,
      ApplicationEventPublisher events,
      Clock clock) {
    this.entries = entries;
    this.changes = changes;
    this.sheets = sheets;
    this.settings = settings;
    this.people = people;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Adds a shift that nobody clocked.
   *
   * @param staff a manager of the location or an owner
   * @param locationId the location
   * @param userId who worked
   * @param times when
   * @param reason why it is added
   * @return the shift
   * @throws DomainException with {@link TimeClockErrorCode#NOT_ON_THE_TEAM}, {@link
   *     TimeClockErrorCode#OWN_TIMES}, {@link TimeClockErrorCode#TIMES_NOT_ACCEPTED} or {@link
   *     TimeClockErrorCode#TIMES_OVERLAP}
   */
  @Transactional
  public Detail add(
      StaffMember staff, UUID locationId, UUID userId, ShiftTimes times, String reason) {
    settings.location(staff, locationId);
    requireNotOwn(staff, userId);
    StaffPerson person =
        people
            .find(locationId, userId)
            .orElseThrow(() ->
                new DomainException(
                    TimeClockErrorCode.NOT_ON_THE_TEAM, "That person doesn't work here."));
    Instant now = clock.instant();
    requireAccepted(times, userId, null, now);
    TimeEntry added = save(new TimeEntry(locationId, userId, person.name(), times));
    return keep(staff, added, new Correction(now, reason, null, times), "TIME_ENTRY_ADDED");
  }

  /**
   * Replaces a shift's times.
   *
   * @param staff a manager of its location or an owner
   * @param entryId the shift
   * @param precondition the version the caller last read
   * @param asked the right times; without cash tips, those stay
   * @param reason why they change
   * @return the shift
   * @throws DomainException as {@link #add}, with {@link TimeClockErrorCode#TIME_ENTRY_REMOVED} for
   *     a removed shift, or with {@link PlatformErrorCode#PRECONDITION_FAILED} when it changed
   *     since the caller read it
   */
  @Transactional
  public Detail change(
      StaffMember staff, UUID entryId, IfMatch precondition, ShiftTimes asked, String reason) {
    TimeEntry entry = own(staff, entryId, precondition);
    Instant now = clock.instant();
    requireAccepted(asked, entry.getUserId(), entryId, now);
    ShiftTimes before = entry.getTimes();
    ShiftTimes times = asked.withTipsOf(before);
    entry.correct(times);
    return keep(
        staff, save(entry), new Correction(now, reason, before, times), "TIME_ENTRY_CHANGED");
  }

  /**
   * Takes a shift off the time sheet.
   *
   * @param staff a manager of its location or an owner
   * @param entryId the shift
   * @param precondition the version the caller last read
   * @param reason why
   * @return the removed shift
   * @throws DomainException as {@link #change}
   */
  @Transactional
  public Detail remove(StaffMember staff, UUID entryId, IfMatch precondition, String reason) {
    TimeEntry entry = own(staff, entryId, precondition);
    Instant now = clock.instant();
    entry.remove(now);
    return keep(
        staff,
        save(entry),
        new Correction(now, reason, entry.getTimes(), null),
        "TIME_ENTRY_REMOVED");
  }

  /** A shift that the person may correct, as they last read it. */
  private TimeEntry own(StaffMember staff, UUID entryId, IfMatch precondition) {
    TimeEntry entry = sheets.find(staff, entryId);
    requireNotOwn(staff, entry.getUserId());
    precondition.check(entry.getVersion());
    if (entry.isRemoved()) {
      throw new DomainException(
          TimeClockErrorCode.TIME_ENTRY_REMOVED,
          "This shift was removed. Add a new one if the person did work.");
    }
    return entry;
  }

  private static void requireNotOwn(StaffMember staff, UUID userId) {
    if (!staff.owner() && staff.userId().equals(userId)) {
      throw new DomainException(
          TimeClockErrorCode.OWN_TIMES,
          "Ask another manager or the owner to correct your own hours.");
    }
  }

  private void requireAccepted(ShiftTimes times, UUID userId, @Nullable UUID entryId, Instant now) {
    if (!times.areInOrder()) {
      throw notAccepted(
          "Each time has to be after the one before it, with the breaks inside the shift.");
    }
    Instant in = times.clockedInAt();
    Instant out = times.clockedOutAt();
    if (in.isAfter(now) || (out != null && out.isAfter(now))) {
      throw notAccepted("That time is still to come.");
    }
    if (out == null && !now.isBefore(in.plus(TimeEntry.LONGEST_SHIFT))) {
      throw notAccepted("Fill in when the person stopped working.");
    }
    Instant end = out == null ? now : out;
    if (Duration.between(in, end).compareTo(LONGEST) > 0) {
      throw notAccepted("A shift is at most %d hours long.".formatted(LONGEST.toHours()));
    }
    boolean overlaps =
        entries.findOfPerson(userId, in.minus(LONGEST.multipliedBy(2)), end.plus(LONGEST)).stream()
            .filter(other -> !other.getId().equals(entryId))
            .anyMatch(other -> overlaps(other, in, out, now));
    if (overlaps) {
      throw new DomainException(
          TimeClockErrorCode.TIMES_OVERLAP, "This person has another shift at that time.");
    }
  }

  /** A shift that misses a time is taken for the one moment that is known. */
  private static boolean overlaps(TimeEntry other, Instant in, @Nullable Instant out, Instant now) {
    Instant from = other.getStartedAt();
    Instant to =
        other
            .getClockedOutAt()
            .orElse(other.state(now) == TimeEntry.State.WORKING ? Instant.MAX : from);
    boolean beginsBefore = out == null || from.isBefore(out);
    return beginsBefore && (to.isAfter(in) || (to.equals(from) && !from.isBefore(in)));
  }

  private TimeEntry save(TimeEntry entry) {
    return UniqueConstraints.save(
        () -> entries.saveAndFlush(entry),
        "uq_time_entries_tenant_id_user_id_open",
        () ->
            new DomainException(
                TimeClockErrorCode.TIMES_OVERLAP,
                "This person is at work now in another shift. Fill in when this one ended."));
  }

  private Detail keep(StaffMember staff, TimeEntry entry, Correction made, String action) {
    changes.saveAndFlush(
        new TimeEntryChange(
            entry.getId(),
            new By(staff.userId(), made.at(), made.reason()),
            made.before(),
            made.after()));
    // Whose hours and which are for the restaurant alone, so the log names the shift only.
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, "time_entry", entry.getId().toString()));
    return sheets.detail(staff, entry.getId());
  }

  private static DomainException notAccepted(String detail) {
    return new DomainException(TimeClockErrorCode.TIMES_NOT_ACCEPTED, detail);
  }

  private record Correction(
      Instant at, String reason, @Nullable ShiftTimes before, @Nullable ShiftTimes after) {}
}
