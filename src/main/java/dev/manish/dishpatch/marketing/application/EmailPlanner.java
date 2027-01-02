package dev.manish.dishpatch.marketing.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.marketing.domain.AutomaticEmail;
import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend;
import dev.manish.dishpatch.marketing.domain.AutomaticEmailSend.Guest;
import dev.manish.dishpatch.marketing.domain.EmailKind;
import dev.manish.dishpatch.marketing.infrastructure.AutomaticEmailRepository;
import dev.manish.dishpatch.marketing.infrastructure.AutomaticEmailSendRepository;
import dev.manish.dishpatch.marketing.infrastructure.EmailRuns;
import dev.manish.dishpatch.marketing.infrastructure.OfferGuests;
import dev.manish.dishpatch.marketing.infrastructure.OfferGuests.Pause;
import dev.manish.dishpatch.marketing.infrastructure.OpenLocations;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Picks a day's guests for the automatic emails, once each morning by the restaurant's own clock
 * (KAN-515). It writes down who gets what and schedules the sending in one transaction. The
 * database takes each restaurant day once and each guest's occasion once, so a run that is repeated
 * sends nothing twice. The windows reach back a few days, so a morning the server missed is made up
 * the next day.
 */
@Service
public class EmailPlanner {

  /** From this hour on, until {@link #LAST_HOUR}, the day's guests are picked. */
  static final int FIRST_HOUR = 10;

  /** A server that was away all morning waits for the next one rather than write in the evening. */
  static final int LAST_HOUR = 13;

  /** Nobody gets two automatic offers in this time, as with Toast; a birthday is the exception. */
  static final Duration ANY_PAUSE = Duration.ofDays(28);

  /** Nobody gets two win-back emails in this time (KAN-516). */
  static final Duration WIN_BACK_PAUSE = Duration.ofDays(90);

  /** How long after an order its welcome or thank-you still makes sense. */
  static final int LATE_DAYS = 7;

  /** A birthday entered or changed later than this before the day gives nothing that year. */
  static final int BIRTHDAY_SETTLES = 7;

  /** How far back a win-back goes when the owner includes guests of the past. */
  static final int PAST_MONTHS = 6;

  /** The most guests of the past that get a win-back in a day. */
  static final int PAST_A_DAY = 50;

  /** The most guests of one kind in a day; the others follow the next day. */
  static final int MOST_A_DAY = 1_000;

  /** How long before its end an unused code is mentioned again. */
  static final int REMIND_DAYS = 3;

  /** Time between two emails, so that the mail provider's limit is never near. */
  private static final Duration GAP = Duration.ofSeconds(1);

  private static final MonthDay LEAP_DAY = MonthDay.of(2, 29);

  private static final Logger LOG = LoggerFactory.getLogger(EmailPlanner.class);

  private final AutomaticEmailRepository emails;
  private final AutomaticEmailSendRepository sends;
  private final OfferGuests guests;
  private final OpenLocations open;
  private final EmailRuns runs;
  private final LocationProfiles locations;
  private final OfferWords words;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param emails reads what the owner switched on
   * @param sends writes down who gets what
   * @param guests finds the guests
   * @param open the restaurant's open locations
   * @param runs takes each day once
   * @param locations the locations' clocks and email switch
   * @param words knows whether a free dish is on the menu
   * @param clock the time
   */
  EmailPlanner(
      AutomaticEmailRepository emails,
      AutomaticEmailSendRepository sends,
      OfferGuests guests,
      OpenLocations open,
      EmailRuns runs,
      LocationProfiles locations,
      OfferWords words,
      Clock clock) {
    this.emails = emails;
    this.sends = sends;
    this.guests = guests;
    this.open = open;
    this.runs = runs;
    this.locations = locations;
    this.words = words;
    this.clock = clock;
  }

  /**
   * Plans the bound restaurant's emails for today, if it is morning there and nobody did yet.
   *
   * @param scheduler takes the sending
   * @return how many emails were planned, reminders included
   */
  @Transactional
  public int planToday(SchedulerClient scheduler) {
    List<AutomaticEmail> on =
        emails.findAll().stream()
            .filter(AutomaticEmail::isEnabled)
            .filter(this::hasItsDish)
            .sorted(Comparator.comparing(AutomaticEmail::getKind))
            .toList();
    Optional<LocationProfile> first =
        on.isEmpty()
            ? Optional.empty()
            : open.oldestFirst().stream().findFirst().flatMap(locations::find);
    if (first.isEmpty()) {
      return 0;
    }
    ZonedDateTime now = clock.instant().atZone(first.get().timeZone());
    if (now.getHour() < FIRST_HOUR
        || now.getHour() >= LAST_HOUR
        || !runs.take(first.get().id(), now.toLocalDate())) {
      return 0;
    }
    Turn turn = new Turn(scheduler, clock.instant());
    for (AutomaticEmail email : on) {
      for (Guest guest : guestsOf(email, now)) {
        plan(email.getKind(), guest, first.get().id(), turn);
      }
    }
    remind(on, now, turn);
    LOG.atInfo().setMessage("Automatic emails planned").addKeyValue("items", turn.count).log();
    return turn.count;
  }

  /** A free dish that left the menu holds its email back until the owner picks another one. */
  private boolean hasItsDish(AutomaticEmail email) {
    UUID dish = email.terms().offer().freeItemId();
    return dish == null
        || open.oldestFirst().stream().findFirst().flatMap(at -> words.dish(dish, at)).isPresent();
  }

  private List<Guest> guestsOf(AutomaticEmail email, ZonedDateTime now) {
    LocalDate today = now.toLocalDate();
    ZoneId zone = now.getZone();
    Instant on = email.getEnabledAt().orElseThrow();
    Pause pause = new Pause(now.toInstant().minus(ANY_PAUSE), now.toInstant().minus(ANY_PAUSE));
    int count = email.terms().afterCount();
    Instant lately = later(on, OfferDays.startOf(today.minusDays(LATE_DAYS), zone));
    Instant startOfToday = OfferDays.startOf(today, zone);
    return switch (email.getKind()) {
      case BIRTHDAY -> birthdays(today, count, zone);
      case WELCOME -> guests.newSince(lately, startOfToday, pause, MOST_A_DAY);
      case THANK_YOU -> guests.regulars(count, lately, startOfToday, pause, MOST_A_DAY);
      case WIN_BACK -> winBack(email, now, new Pause(pause.anySince(), sinceLastWinBack(now)));
    };
  }

  /** Guests whose quiet days are over today, then a few of those who were gone before. */
  private List<Guest> winBack(AutomaticEmail email, ZonedDateTime now, Pause pause) {
    LocalDate today = now.toLocalDate();
    ZoneId zone = now.getZone();
    int days = email.terms().afterCount();
    LocalDate switchedOn = email.getEnabledAt().orElseThrow().atZone(zone).toLocalDate();
    Instant due = OfferDays.startOf(today.minusDays(days - 1L), zone);
    Instant fromThenOn = OfferDays.startOf(switchedOn.minusDays(days), zone);
    List<Guest> found = new ArrayList<>(guests.quietSince(fromThenOn, due, pause, MOST_A_DAY));
    if (email.isIncludePast()) {
      Instant past = OfferDays.startOf(today.minusMonths(PAST_MONTHS), zone);
      if (past.isBefore(fromThenOn)) {
        found.addAll(guests.quietSince(past, earlier(fromThenOn, due), pause, PAST_A_DAY));
      }
    }
    return found;
  }

  /** Guests whose birthday lies in the days from today on, each year's birthdays apart. */
  private List<Guest> birthdays(LocalDate today, int daysBefore, ZoneId zone) {
    List<Guest> found = new ArrayList<>();
    // One day at a time: how early a birthday must have been entered depends on the day.
    LongStream.rangeClosed(0, daysBefore)
        .mapToObj(today::plusDays)
        .forEach(day ->
            found.addAll(
                guests.birthdays(
                    day,
                    birthdaysOn(day),
                    OfferDays.startOf(day.minusDays(BIRTHDAY_SETTLES - 1L), zone),
                    MOST_A_DAY)));
    return found;
  }

  /** Who has their birthday on a day: February 29 is kept on February 28 in other years. */
  static Set<MonthDay> birthdaysOn(LocalDate day) {
    return Stream.of(LEAP_DAY, MonthDay.from(day))
        .filter(entered -> entered.atYear(day.getYear()).equals(day))
        .collect(Collectors.toUnmodifiableSet());
  }

  private void plan(EmailKind kind, Guest guest, UUID firstLocation, Turn turn) {
    Optional<LocationProfile> at =
        Optional.ofNullable(guest.locationId())
            .filter(open.oldestFirst()::contains)
            .or(() -> Optional.of(firstLocation))
            .flatMap(locations::find);
    if (at.filter(LocationProfile::sendsOrderEmails).isEmpty()) {
      return;
    }
    AutomaticEmailSend send =
        sends.saveAndFlush(new AutomaticEmailSend(kind, guest, at.get().id(), clock.instant()));
    turn.schedule(AutomaticEmailTask.SEND, send.getId());
  }

  private void remind(List<AutomaticEmail> on, ZonedDateTime now, Turn turn) {
    Set<EmailKind> kinds =
        on.stream()
            .filter(AutomaticEmail::isRemind)
            .map(AutomaticEmail::getKind)
            .collect(Collectors.toUnmodifiableSet());
    if (kinds.isEmpty()) {
      return;
    }
    LocalDate today = now.toLocalDate();
    guests
        .withUnusedCode(
            kinds,
            now.toInstant(),
            OfferDays.startOf(today.plusDays(REMIND_DAYS + 1L), now.getZone()),
            OfferDays.startOf(today.minusDays(REMIND_DAYS - 1L), now.getZone()),
            MOST_A_DAY)
        .forEach(id -> turn.schedule(AutomaticEmailTask.REMIND, id));
  }

  private static Instant sinceLastWinBack(ZonedDateTime now) {
    return now.toInstant().minus(WIN_BACK_PAUSE);
  }

  private static Instant later(Instant a, Instant b) {
    return a.isAfter(b) ? a : b;
  }

  private static Instant earlier(Instant a, Instant b) {
    return a.isBefore(b) ? a : b;
  }

  /** Hands out the times at which a run's emails go out, one after the other. */
  private static final class Turn {

    private final SchedulerClient scheduler;
    private final Instant start;
    private int count;

    Turn(SchedulerClient scheduler, Instant start) {
      this.scheduler = scheduler;
      this.start = start;
    }

    void schedule(TaskDescriptor<AutomaticEmailTask> task, UUID sendId) {
      scheduler.scheduleIfNotExists(
          task.instance(sendId.toString())
              .data(new AutomaticEmailTask(sendId, TenantTaskData.currentTenantId()))
              .scheduledTo(start.plus(GAP.multipliedBy(count))));
      count++;
    }
  }
}
