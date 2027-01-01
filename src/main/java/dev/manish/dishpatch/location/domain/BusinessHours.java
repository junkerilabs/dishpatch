package dev.manish.dishpatch.location.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Whether a location is open and takes orders at a given moment, when it next opens and closes, and
 * which times an order can be ready at. One answer for every module, worked out from the location's
 * own time zone and never the server's.
 *
 * <p>The rules, from the business-rules log:
 *
 * <ul>
 *   <li>A day with no hours is closed (BR-009), and so is a location with no hours at all.
 *   <li>Hours that run past midnight belong to the day they started on (BR-020).
 *   <li>A close time of 00:00 is the end of that day (BR-021).
 *   <li>Today is the location's date in its own zone (BR-022).
 *   <li>Orders are taken from opening until the close time less the last order buffer, that minute
 *       included.
 *   <li>Special hours replace the weekly hours that start on their date.
 * </ul>
 *
 * <p>Times are worked out as instants, so the days the clocks change need no special case: a window
 * that starts in the hour the clocks skip opens that much later on the clock (02:30 becomes 03:30,
 * as {@link ZonedDateTime#of} resolves it), a window that starts in the repeated hour opens the
 * first time round, and an opening that runs through the repeated hour lasts an hour longer. The
 * component reads nothing but its inputs; callers pass the time from their injected {@link
 * java.time.Clock}.
 */
public final class BusinessHours {

  /**
   * How far ahead the next opening and the order times are looked for. Callers load special hours
   * from the day before today, whose late hours can run past midnight, to at least one day more
   * than this after today, which tells whether an opening ends with the lookahead or runs on past
   * it.
   */
  public static final int LOOKAHEAD_DAYS = 31;

  /** The closure value for a location with no early closure running. */
  public static final Instant NOT_CLOSED = Instant.MIN;

  private final ZoneId zone;
  private final Map<DayOfWeek, List<OpeningWindow>> weekly;
  private final Map<LocalDate, Optional<OpeningWindow>> special;
  private final Duration lastOrderBuffer;
  private final Instant closedUntil;
  private final boolean acceptingOrders;

  /**
   * Hours for one location.
   *
   * @param zone the location's time zone
   * @param weekly the weekly windows
   * @param special the dates whose hours replace the weekly ones: a window, or empty for closed
   * @param lastOrderBuffer how long before closing orders stop
   * @param closedUntil when an early closure ends, or {@link #NOT_CLOSED} when there is none
   * @param acceptingOrders false while the location has paused online ordering
   */
  public BusinessHours(
      ZoneId zone,
      Collection<OpeningWindow> weekly,
      Map<LocalDate, Optional<OpeningWindow>> special,
      Duration lastOrderBuffer,
      Instant closedUntil,
      boolean acceptingOrders) {
    this.zone = Objects.requireNonNull(zone, "zone");
    this.weekly = weekly.stream().collect(Collectors.groupingBy(OpeningWindow::day));
    this.special = Map.copyOf(special);
    this.lastOrderBuffer = Objects.requireNonNull(lastOrderBuffer, "lastOrderBuffer");
    this.closedUntil = Objects.requireNonNull(closedUntil, "closedUntil");
    this.acceptingOrders = acceptingOrders;
  }

  /**
   * The hours of a location, with the special hours loaded for it.
   *
   * @param location the location with its weekly hours
   * @param specialHours its special hours, covering at least the day before today to the day after
   *     the lookahead
   * @return the hours
   */
  public static BusinessHours of(Location location, Collection<SpecialHours> specialHours) {
    return new BusinessHours(
        location.getTimeZone(),
        location.getWeeklyHours(),
        specialHours.stream()
            .collect(Collectors.toMap(SpecialHours::getDate, SpecialHours::window)),
        Duration.ofMinutes(location.getOrderingRules().lastOrderBufferMinutes()),
        location.getClosedUntil().orElse(NOT_CLOSED),
        location.isAcceptingOrders());
  }

  /**
   * Whether the doors are open, whatever the last order time.
   *
   * @param at the moment
   * @return true between an opening and its close time
   */
  public boolean isOpenAt(Instant at) {
    return periodAt(at).isPresent();
  }

  /**
   * Since when the doors have been open.
   *
   * @param at the moment
   * @return the last opening, or the end of an early closure after it; empty while closed
   */
  public Optional<Instant> openSince(Instant at) {
    return inEarlyClosure(at)
        ? Optional.empty()
        : periodAt(at).map(period -> max(period.opens(), closedUntil));
  }

  /**
   * When the doors last closed.
   *
   * @param at the moment to look back from
   * @return the end of the last opening that was over by then, among those that started on that day
   *     or the day before
   */
  public Optional<Instant> lastClosing(Instant at) {
    return periodsAround(at).stream()
        .map(Period::closes)
        .filter(closing -> !closing.isAfter(at))
        .max(Comparator.naturalOrder());
  }

  /**
   * Whether an order placed now is taken: the location is open, it is no later than the last order
   * time, ordering is not paused and no early closure is running. Compared to the minute, as the
   * last order time is a minute on the clock.
   *
   * @param at the moment
   * @return true when an order is taken
   */
  public boolean takesOrdersAt(Instant at) {
    Instant minute = at.truncatedTo(ChronoUnit.MINUTES);
    return acceptingOrders
        && !inEarlyClosure(minute)
        && periodAt(minute).filter(period -> !minute.isAfter(period.lastOrder())).isPresent();
  }

  /**
   * Whether staff stopped online orders, whatever the hours (KAN-497).
   *
   * @param at the moment
   * @return true until they start again, or until the early closure ends
   */
  public boolean isPausedAt(Instant at) {
    return !acceptingOrders || inEarlyClosure(at);
  }

  /**
   * When the location next starts taking orders.
   *
   * @param from the moment to look from
   * @return the moment, or empty when it takes orders now, has paused ordering, or does not open
   *     within the lookahead
   */
  public Optional<Instant> nextOpening(Instant from) {
    if (!acceptingOrders || takesOrdersAt(from)) {
      return Optional.empty();
    }
    Instant earliest = max(closedUntil, from);
    return periodsFrom(from).stream()
        .flatMap(period -> {
          // An opening shorter than the last order buffer never takes an order.
          Instant opening = max(period.opens(), earliest);
          return opening.isAfter(period.lastOrder()) ? Stream.empty() : Stream.of(opening);
        })
        .filter(opening -> opening.isAfter(from))
        .findFirst();
  }

  /**
   * When the doors next close: the end of the current opening, or of the next one when closed now.
   *
   * @param from the moment to look from
   * @return the moment, or empty when the location does not open within the lookahead, or opens and
   *     then stays open past it, as one that never closes does
   */
  public Optional<Instant> nextClosing(Instant from) {
    LocalDate dayAfter = from.atZone(zone).toLocalDate().plusDays(LOOKAHEAD_DAYS + 1L);
    // An opening that lasts through the day after the lookahead only seems to end there, because
    // no later hours are read.
    return periodsUntil(from, dayAfter).stream()
        .findFirst()
        .filter(period -> period.opens().isBefore(dayAfter.atStartOfDay(zone).toInstant()))
        .map(Period::closes)
        .filter(closing -> closing.isBefore(dayAfter.plusDays(1).atStartOfDay(zone).toInstant()));
  }

  /**
   * The times an order placed now could be ready at, for a customer to pick from. A time is offered
   * when it is at least the preparation time away, the kitchen has had the preparation time since
   * opening, and the doors are still open. Times fall on the step in the location's local time,
   * such as every quarter hour.
   *
   * @param from the moment the order is placed
   * @param preparation how long the order takes to prepare
   * @param step the gap between offered times; a whole number of minutes, at least one
   * @param limit the most times to return
   * @return the times in order, empty while ordering is paused or an early closure runs past them
   */
  public List<Instant> readyTimes(Instant from, Duration preparation, Duration step, int limit) {
    if (step.toMinutes() < 1
        || step.toSecondsPart() != 0
        || step.toNanosPart() != 0
        || limit < 1
        || !acceptingOrders) {
      return List.of();
    }
    Instant earliest = from.plus(preparation);
    if (closedUntil.isAfter(from)) {
      earliest = max(earliest, closedUntil.plus(preparation));
    }
    List<Instant> times = new ArrayList<>();
    for (Period period : periodsFrom(from)) {
      Instant start = period.opens().plus(preparation);
      Instant candidate = alignUp(start.isBefore(earliest) ? earliest : start, step);
      while (!candidate.isAfter(period.closes()) && times.size() < limit) {
        times.add(candidate);
        candidate = alignUp(candidate.plus(step), step);
      }
      if (times.size() == limit) {
        break;
      }
    }
    return List.copyOf(times);
  }

  private boolean inEarlyClosure(Instant at) {
    return at.isBefore(closedUntil);
  }

  private Optional<Period> periodAt(Instant at) {
    return periodsAround(at).stream()
        .filter(period -> !at.isBefore(period.opens()) && at.isBefore(period.closes()))
        .findFirst();
  }

  /**
   * The openings that could cover a moment: those starting the day before its local date, on it, or
   * the day after, which can extend an opening that runs to midnight and so its last order time.
   */
  private List<Period> periodsAround(Instant at) {
    LocalDate today = at.atZone(zone).toLocalDate();
    return merge(datesBetween(today.minusDays(1), today.plusDays(1)));
  }

  /** The openings still running at, or starting after, a moment, within the lookahead. */
  private List<Period> periodsFrom(Instant from) {
    return periodsUntil(from, from.atZone(zone).toLocalDate().plusDays(LOOKAHEAD_DAYS));
  }

  /** The openings still running at, or starting after, a moment, up to those of a last date. */
  private List<Period> periodsUntil(Instant from, LocalDate last) {
    LocalDate yesterday = from.atZone(zone).toLocalDate().minusDays(1);
    return merge(datesBetween(yesterday, last)).stream()
        .filter(period -> period.closes().isAfter(from))
        .toList();
  }

  private List<Period> datesBetween(LocalDate first, LocalDate last) {
    List<Period> periods = new ArrayList<>();
    for (LocalDate date = first; !date.isAfter(last); date = date.plusDays(1)) {
      for (OpeningWindow window : windowsOn(date)) {
        periods.add(period(date, window));
      }
    }
    return periods;
  }

  private List<OpeningWindow> windowsOn(LocalDate date) {
    if (special.containsKey(date)) { // an empty window marks a closed date
      return special.get(date).stream().toList();
    }
    return weekly.getOrDefault(date.getDayOfWeek(), List.of());
  }

  private Period period(LocalDate date, OpeningWindow window) {
    Instant opens = ZonedDateTime.of(date, window.opensAt(), zone).toInstant();
    boolean nextDay =
        window.closesAt().equals(LocalTime.MIDNIGHT)
            || !window.closesAt().isAfter(window.opensAt());
    LocalDate closingDate = nextDay ? date.plusDays(1) : date;
    Instant closes = ZonedDateTime.of(closingDate, window.closesAt(), zone).toInstant();
    return new Period(opens, closes);
  }

  /** Joins openings that overlap or touch, such as late hours running into the next day's. */
  private List<Period> merge(List<Period> periods) {
    List<Period> sorted = periods.stream().sorted(Comparator.comparing(Period::opens)).toList();
    List<Period> merged = new ArrayList<>();
    for (Period period : sorted) {
      Period last = merged.isEmpty() ? null : merged.getLast();
      if (last != null && !period.opens().isAfter(last.closes())) {
        merged.set(
            merged.size() - 1, new Period(last.opens(), max(last.closes(), period.closes())));
      } else {
        merged.add(period);
      }
    }
    return merged.stream().map(this::withLastOrder).toList();
  }

  private Period withLastOrder(Period period) {
    return new Period(period.opens(), period.closes(), period.closes().minus(lastOrderBuffer));
  }

  /**
   * The first moment at or after an instant whose local clock time falls on the step. Rounded on
   * the wall clock, so the night the clocks go back keeps the same local grid.
   */
  private Instant alignUp(Instant instant, Duration step) {
    LocalDateTime local = instant.atZone(zone).toLocalDateTime();
    LocalDateTime minute = local.truncatedTo(ChronoUnit.MINUTES);
    if (minute.isBefore(local)) {
      minute = minute.plusMinutes(1);
    }
    long stepMinutes = step.toMinutes();
    long remainder = (minute.getHour() * 60L + minute.getMinute()) % stepMinutes;
    LocalDateTime aligned = remainder == 0 ? minute : minute.plusMinutes(stepMinutes - remainder);
    ZonedDateTime resolved = aligned.atZone(zone);
    if (resolved.toInstant().isBefore(instant)) {
      // In the repeated hour, the earlier offset can fall before the instant.
      resolved = resolved.withLaterOffsetAtOverlap();
    }
    return resolved.toInstant();
  }

  private static Instant max(Instant a, Instant b) {
    return a.isAfter(b) ? a : b;
  }

  /**
   * One stretch of time the doors are open.
   *
   * @param opens when it opens
   * @param closes when it closes
   * @param lastOrder the last moment an order is taken
   */
  private record Period(Instant opens, Instant closes, Instant lastOrder) {

    Period(Instant opens, Instant closes) {
      this(opens, closes, closes);
    }
  }
}
