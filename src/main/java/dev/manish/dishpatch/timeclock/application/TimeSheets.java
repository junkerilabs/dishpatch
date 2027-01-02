package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.identity.AccountNames;
import dev.manish.dishpatch.identity.StaffDirectory;
import dev.manish.dishpatch.identity.StaffDirectory.StaffPerson;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange;
import dev.manish.dishpatch.timeclock.domain.TimePunch;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryChangeRepository;
import dev.manish.dishpatch.timeclock.infrastructure.TimeEntryRepository;
import dev.manish.dishpatch.timeclock.infrastructure.TimePunchRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What a location's managers and the owners read of people's hours: who is at work now, the time
 * sheet of some days, and one shift with all that happened to it. The hours are those worked at the
 * one location.
 */
@Service
public class TimeSheets {

  /** The most whole weeks in one time sheet that names no last day. */
  public static final int MAX_WEEKS = 5;

  /** The most shifts that are named as needing a look. */
  private static final int MOST_UNCLEAR = 50;

  private final TimeEntryRepository entries;
  private final TimePunchRepository punches;
  private final TimeEntryChangeRepository changes;
  private final WeekSettings settings;
  private final StaffDirectory people;
  private final AccountNames names;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param entries the shifts
   * @param punches what people pressed
   * @param changes the corrections
   * @param settings how each location counts a week
   * @param people who works where
   * @param names the names behind user ids
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  TimeSheets(
      TimeEntryRepository entries,
      TimePunchRepository punches,
      TimeEntryChangeRepository changes,
      WeekSettings settings,
      StaffDirectory people,
      AccountNames names,
      ApplicationEventPublisher events,
      Clock clock) {
    this.entries = entries;
    this.punches = punches;
    this.changes = changes;
    this.settings = settings;
    this.people = people;
    this.names = names;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Who is at work at a location now, and which shifts a manager should look at.
   *
   * @param staff a manager of the location or an owner
   * @param locationId the location
   * @return the shifts, with the location's time zone
   */
  @Transactional(readOnly = true)
  public Now now(StaffMember staff, UUID locationId) {
    LocationProfile location = settings.location(staff, locationId);
    Instant now = clock.instant();
    return new Now(
        now,
        location.timeZone(),
        entries.findOpenAt(locationId).stream()
            .filter(entry -> entry.state(now) == TimeEntry.State.WORKING)
            .toList(),
        entries.findUnclearAt(locationId, Limit.of(MOST_UNCLEAR)).stream()
            .filter(entry -> !entry.problems(now).isEmpty())
            .toList());
  }

  /**
   * The time sheet of some days.
   *
   * @param staff a manager of the location or an owner
   * @param locationId the location
   * @param asked the days
   * @return everybody who worked on them, by name
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode#DATES_NOT_ACCEPTED} for days that
   *     a time sheet can't cover
   */
  @Transactional(readOnly = true)
  public Sheet sheet(StaffMember staff, UUID locationId, Days.Asked asked) {
    LocationProfile location = settings.location(staff, locationId);
    WeekRules rules = settings.of(locationId);
    ZoneId zone = location.timeZone();
    Instant now = clock.instant();
    Days days = asked.at(rules, LocalDate.ofInstant(now, zone));
    // The whole of a week that the days cut, because its overtime depends on all of it.
    Days read = days.wholeWeeks(rules);
    List<LocalDate> weeks = days.weeks(rules);
    Map<UUID, List<TimeEntry>> shifts =
        entries
            .findByLocationIdAndStartedAtGreaterThanEqualAndStartedAtLessThanOrderByStartedAt(
                locationId, read.start(zone), read.end(zone))
            .stream()
            .collect(Collectors.groupingBy(TimeEntry::getUserId));
    List<StaffPerson> team = people.at(locationId);
    Map<UUID, String> teamNames =
        team.stream().collect(Collectors.toMap(StaffPerson::id, StaffPerson::name));
    Map<UUID, String> numbers = people.numbers(shifts.keySet());
    return new Sheet(
        now,
        location,
        rules,
        days,
        weeks,
        shifts.values().stream()
            .map(own -> {
              TimeEntry last = own.getLast();
              return new Person(
                  last.getUserId(),
                  // Somebody who left keeps the name they had at work.
                  teamNames.getOrDefault(last.getUserId(), last.getPersonName()),
                  numbers.get(last.getUserId()),
                  weeks.stream()
                      .map(week -> WorkWeek.of(week, own, zone, rules, now).within(days, zone, now))
                      .toList());
            })
            .filter(person -> person.weeks().stream().anyMatch(week -> !week.shifts().isEmpty()))
            .sorted(Comparator.comparing(Person::name, String.CASE_INSENSITIVE_ORDER))
            .toList(),
        team,
        changes.findCorrectedAt(locationId, days.start(zone), days.end(zone)),
        punches.findOfflineAt(locationId, days.start(zone), days.end(zone)));
  }

  /**
   * The same time sheets for a file, which the audit log names.
   *
   * @param staff a manager of the location or an owner
   * @param locationId the location
   * @param asked the days
   * @param everyLocation whether the file also has the other locations where they may read hours
   * @param userIds the only people in it, or empty for everybody
   * @return the time sheet of each location, by its name
   * @throws DomainException as {@link #sheet} does
   */
  @Transactional
  public List<Sheet> export(
      StaffMember staff,
      UUID locationId,
      Days.Asked asked,
      boolean everyLocation,
      Set<UUID> userIds) {
    List<Sheet> sheets =
        read(staff, locationId, asked, everyLocation).stream()
            .map(sheet -> sheet.of(userIds))
            .sorted(
                Comparator.comparing(
                    sheet -> sheet.location().name(), String.CASE_INSENSITIVE_ORDER))
            .toList();
    sheets.forEach(sheet ->
        events.publishEvent(
            new AuditEvent(
                "TIME_SHEET_EXPORTED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "location",
                sheet.location().id().toString())));
    return sheets;
  }

  /** The time sheet of a location, and after it those of the others when they are wanted. */
  List<Sheet> read(StaffMember staff, UUID locationId, Days.Asked asked, boolean everyLocation) {
    Sheet here = sheet(staff, locationId, asked);
    return Stream.concat(
            Stream.of(here),
            everyLocation
                ? others(staff, here).map(other -> sheet(staff, other, asked))
                : Stream.empty())
        .toList();
  }

  /** The other locations that exist, where somebody worked on those days or close to them. */
  private Stream<UUID> others(StaffMember staff, Sheet here) {
    Days around = new Days(here.days().first().minusDays(8), here.days().last().plusDays(8));
    ZoneId zone = here.timeZone();
    return entries.findLocations(around.start(zone), around.end(zone)).stream()
        .filter(staff::worksAt)
        .filter(id -> !id.equals(here.location().id()))
        .filter(settings::exists);
  }

  /**
   * One shift, with what was pressed and every correction.
   *
   * @param staff a manager of its location or an owner
   * @param entryId the shift
   * @return the shift and its history
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when there is none, or it is
   *     at another location than theirs
   */
  @Transactional(readOnly = true)
  public Detail detail(StaffMember staff, UUID entryId) {
    TimeEntry entry = find(staff, entryId);
    List<TimeEntryChange> corrections =
        changes.findByTimeEntryIdInOrderByChangedAt(Set.of(entryId));
    return new Detail(
        clock.instant(),
        settings.location(staff, entry.getLocationId()).timeZone(),
        entry,
        punches.findByTimeEntryIdInOrderByPunchedAt(Set.of(entryId)),
        corrections,
        namesOf(corrections));
  }

  /** A shift at one of the person's locations. */
  TimeEntry find(StaffMember staff, UUID entryId) {
    return entries
        .findById(entryId)
        .filter(entry -> staff.worksAt(entry.getLocationId()))
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such shift"));
  }

  private Map<UUID, String> namesOf(Collection<TimeEntryChange> corrections) {
    return corrections.stream()
        .map(TimeEntryChange::getChangedBy)
        .distinct()
        .collect(Collectors.toMap(Function.identity(), id -> names.ofUser(id).orElse("")));
  }

  /**
   * Who is at work now.
   *
   * @param now the server's time
   * @param timeZone the location's time zone
   * @param working the shifts going on, earliest first
   * @param unclear the shifts in which a time is missing or something doesn't fit, latest first
   */
  public record Now(
      Instant now, ZoneId timeZone, List<TimeEntry> working, List<TimeEntry> unclear) {}

  /**
   * The time sheet of some days.
   *
   * @param now the server's time
   * @param location the location
   * @param rules how the location counts a week
   * @param days the days it covers
   * @param weeks the first day of each week that has one of them
   * @param people everybody who worked on them, by name
   * @param team everybody who works at the location now, by name
   * @param corrected the shifts that a manager added or changed
   * @param offline the shifts of which a till sent something later
   */
  public record Sheet(
      Instant now,
      LocationProfile location,
      WeekRules rules,
      Days days,
      List<LocalDate> weeks,
      List<Person> people,
      List<StaffPerson> team,
      Set<UUID> corrected,
      Set<UUID> offline) {

    /**
     * The location's time zone.
     *
     * @return the zone its days are in
     */
    public ZoneId timeZone() {
      return location.timeZone();
    }

    /** The same time sheet with some people alone, or with everybody when none are named. */
    Sheet of(Set<UUID> userIds) {
      return userIds.isEmpty()
          ? this
          : new Sheet(
              now,
              location,
              rules,
              days,
              weeks,
              people.stream().filter(person -> userIds.contains(person.userId())).toList(),
              team,
              corrected,
              offline);
    }
  }

  /**
   * One person's weeks.
   *
   * @param userId the person
   * @param name their name
   * @param employeeNumber the number that payroll knows them by, or null for none
   * @param weeks their work in each week of the time sheet
   */
  public record Person(
      UUID userId, String name, @Nullable String employeeNumber, List<WorkWeek> weeks) {}

  /**
   * One shift with its history.
   *
   * @param now the server's time
   * @param timeZone the location's time zone
   * @param entry the shift
   * @param punches what the person pressed
   * @param changes the corrections, earliest first
   * @param names the names of whoever made them
   */
  public record Detail(
      Instant now,
      ZoneId timeZone,
      TimeEntry entry,
      List<TimePunch> punches,
      List<TimeEntryChange> changes,
      Map<UUID, String> names) {}
}
