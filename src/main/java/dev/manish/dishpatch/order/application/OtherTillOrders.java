package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.PairedPrograms;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.order.domain.OtherTillEntry;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Answer;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Known;
import dev.manish.dishpatch.order.domain.OtherTillEntry.Report;
import dev.manish.dishpatch.order.domain.OtherTillEntry.State;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OtherTillRows;
import dev.manish.dishpatch.order.infrastructure.OtherTillRows.Times;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The way of our orders into a till that is not ours (KAN-439). A paired program asks which still
 * have to go in, puts them in and says how that went. One that failed, or that nobody put in within
 * the hour, waits for a person, who sends it after all or says that they rang it in.
 *
 * <p>Nothing here puts an order in twice: the program marks each order in that till, and an order
 * that a person rang in is never offered to it again.
 */
@Service
public class OtherTillOrders {

  /** Older than this, somebody may have rung it in already, so it doesn't go in by itself. */
  static final Duration LATE = Duration.ofMinutes(60);

  /** How long an order that waits for a person stays on the list. */
  static final Duration KEPT = Duration.ofDays(3);

  /** The most orders in one answer to the program, which asks again at once. */
  static final int MAX_FOR_PROGRAM = 20;

  /** The most orders on the list for a person. */
  static final int MAX_FOR_PERSON = 100;

  private final OtherTillRows rows;
  private final OrderRepository orders;
  private final OrderQueries queries;
  private final PairedPrograms programs;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param rows how far each order came
   * @param orders reads the orders
   * @param queries shows them
   * @param programs since when a program passes the location's orders on
   * @param clock the time
   */
  OtherTillOrders(
      OtherTillRows rows,
      OrderRepository orders,
      OrderQueries queries,
      PairedPrograms programs,
      Clock clock) {
    this.rows = rows;
    this.orders = orders;
    this.queries = queries;
    this.programs = programs;
    this.clock = clock;
  }

  /**
   * The orders that still have to go in, and those that went in and changed since, the oldest
   * first.
   *
   * @param locationId the location
   * @return the orders; empty while no program passes them on
   */
  @Transactional(readOnly = true)
  public List<ForProgram> forProgram(UUID locationId) {
    return times(locationId)
        .map(times -> rows.forProgram(locationId, times, MAX_FOR_PROGRAM))
        .orElse(List.of())
        .stream()
        .map(entry ->
            new ForProgram(
                entry, queries.staffDetailOf(orders.findById(entry.orderId()).orElseThrow())))
        .toList();
  }

  /**
   * The orders that wait for a person, the oldest first.
   *
   * @param locationId the location
   * @return the orders; empty while no program passes them on
   */
  @Transactional(readOnly = true)
  public List<ForPerson> forPerson(UUID locationId) {
    List<OtherTillEntry> entries =
        times(locationId)
            .map(times -> rows.forPerson(locationId, times, MAX_FOR_PERSON))
            .orElse(List.of());
    Map<UUID, Summary> found =
        queries.summaries(entries.stream().map(OtherTillEntry::orderId).toList()).stream()
            .collect(Collectors.toMap(Summary::id, Function.identity()));
    return entries.stream().map(entry -> new ForPerson(entry, found.get(entry.orderId()))).toList();
  }

  /**
   * Keeps what the program did with an order. The same report again changes nothing.
   *
   * @param locationId the location
   * @param orderId the order
   * @param report what it did
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the location has no
   *     such order
   */
  @Transactional
  public void report(UUID locationId, UUID orderId, Report report) {
    Known known = known(locationId, orderId);
    boolean isIn = isIn(report.state());
    if (known.answer().filter(Answer.RANG_IN::equals).isPresent()) {
      if (!isIn) {
        return;
      }
      // It was on its way in while somebody rang it in by hand: now it is there twice.
      rows.report(
          locationId,
          orderId,
          new Report(
              State.FOLLOW_UP,
              report.otherNumber(),
              Optional.of("Rang in by hand and sent: void one of the two in the other till"),
              report.version()),
          clock.instant());
      return;
    }
    if (!isIn && known.otherNumber().isPresent()) {
      // An older answer that arrives late. What is in there stays in.
      return;
    }
    rows.report(locationId, orderId, report, clock.instant());
  }

  /**
   * Keeps what a person decided about an order that waits for them.
   *
   * @param locationId the location
   * @param orderId the order
   * @param answer what they decided
   * @param answeredBy who, or null for whoever is beside the other till
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the location has no
   *     such order, or {@code STALE_VERSION} when it does not wait any more: somebody answered
   *     otherwise, or it went in
   */
  @Transactional
  public void answer(UUID locationId, UUID orderId, Answer answer, @Nullable UUID answeredBy) {
    Known known = known(locationId, orderId);
    if (known.answer().filter(answer::equals).isPresent()) {
      return;
    }
    if (known.state().filter(State.FOLLOW_UP::equals).isPresent() && answer == Answer.RANG_IN) {
      rows.done(locationId, orderId);
      return;
    }
    if (known.state().filter(OtherTillOrders::isIn).isPresent()
        || known.answer().filter(Answer.RANG_IN::equals).isPresent()) {
      throw new DomainException(
          PlatformErrorCode.STALE_VERSION,
          "This order is in the other till already. Look at the list again.");
    }
    rows.answer(locationId, orderId, answer, answeredBy, clock.instant());
  }

  private static boolean isIn(State state) {
    return state == State.IN || state == State.FOLLOW_UP;
  }

  private Known known(UUID locationId, UUID orderId) {
    return rows.lock(locationId, orderId).orElseThrow(OrderQueries::notFound);
  }

  private Optional<Times> times(UUID locationId) {
    Instant now = clock.instant();
    Instant kept = now.minus(KEPT);
    return programs
        .linkedSince(locationId)
        .map(since -> new Times(since.isAfter(kept) ? since : kept, now.minus(LATE)));
  }

  /**
   * An order for the program.
   *
   * @param entry how far it came
   * @param order the order
   */
  public record ForProgram(OtherTillEntry entry, Detail order) {}

  /**
   * An order that waits for a person.
   *
   * @param entry how far it came; no state when the program never spoke of it
   * @param order the order
   */
  public record ForPerson(OtherTillEntry entry, Summary order) {}
}
