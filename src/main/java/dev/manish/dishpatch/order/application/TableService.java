package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.menu.DiningRooms;
import dev.manish.dishpatch.menu.DiningRooms.Course;
import dev.manish.dishpatch.menu.DiningRooms.Seat;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.application.TableAsk.LineAsk;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Turns the tables and courses that staff name into what an order keeps of them (KAN-485). */
@Component
class TableService {

  private final DiningRooms rooms;

  /**
   * Creates it.
   *
   * @param rooms knows the location's tables and courses
   */
  TableService(DiningRooms rooms) {
    this.rooms = rooms;
  }

  /**
   * Where the guests sit.
   *
   * @param locationId the order's location
   * @param ask what staff ask for
   * @param was where they sat until now
   * @param fulfillment how the order is served now; whoever takes it away leaves the table
   * @return the table with its name now, unless they stay at the one they had
   * @throws DomainException {@code VALIDATION_FAILED} when the location has no such table
   */
  Seating seating(UUID locationId, TableAsk ask, Seating was, Fulfillment fulfillment) {
    if (fulfillment != Fulfillment.FOR_HERE) {
      return new Seating(Optional.empty(), ask.guests().or(was::guests));
    }
    Optional<Seat> table =
        ask.tableId()
            .filter(id -> was.table().filter(seat -> seat.tableId().equals(id)).isEmpty())
            .map(id -> table(locationId, id))
            .or(was::table);
    return new Seating(table, ask.guests().or(was::guests));
  }

  /**
   * One table.
   *
   * @param locationId the location
   * @param tableId the table
   * @return the table with its name now
   * @throws DomainException {@code VALIDATION_FAILED} when the location has no such table
   */
  Seat table(UUID locationId, UUID tableId) {
    return rooms
        .table(locationId, tableId)
        .orElseThrow(() -> refused("tableId names no table of this location."));
  }

  /**
   * How new lines are served.
   *
   * @param locationId the location
   * @param asks what staff ask for, line by line
   * @return how each is served
   * @throws DomainException {@code VALIDATION_FAILED} for a course that the location does not have,
   *     or a held line without one
   */
  List<LineService> lines(UUID locationId, List<LineAsk> asks) {
    Map<UUID, Course> courses = courses(locationId, asks);
    return asks.stream().map(ask -> line(LineService.NONE, ask, courses)).toList();
  }

  /**
   * How lines that stay are served from now on.
   *
   * @param locationId the location
   * @param was how each was served
   * @param asks what staff ask for, by line
   * @return how each of those lines is served
   * @throws DomainException as {@link #lines} does, and for a line that the kitchen has and that is
   *     to be held back
   */
  Map<UUID, LineService> kept(
      UUID locationId, Map<UUID, LineService> was, Map<UUID, LineAsk> asks) {
    Map<UUID, Course> courses = courses(locationId, asks.values());
    Map<UUID, LineService> served = new HashMap<>();
    asks.forEach((id, ask) -> {
      LineService before = was.get(id);
      if (!before.held() && ask.held().orElse(false)) {
        throw refused("The kitchen has this dish already, so it can't be held back.");
      }
      served.put(id, line(before, ask, courses));
    });
    return served;
  }

  private Map<UUID, Course> courses(UUID locationId, Collection<LineAsk> asks) {
    return rooms.courses(
        locationId,
        asks.stream().flatMap(ask -> ask.courseId().stream()).collect(Collectors.toSet()));
  }

  private static LineService line(LineService was, LineAsk ask, Map<UUID, Course> courses) {
    Optional<Course> course =
        ask.courseId()
            .map(id ->
                Optional.ofNullable(courses.get(id))
                    .orElseThrow(() -> refused("courseId names no course of this location.")))
            .or(was::course);
    boolean held = ask.held().orElse(was.held());
    if (held && course.isEmpty()) {
      throw refused("A dish is held for its course, so name one with courseId.");
    }
    return new LineService(
        ask.seat().isPresent() ? ask.seat().filter(seat -> seat > 0) : was.seat(),
        course,
        held,
        was.sentAt(),
        was.servedAt());
  }

  private static DomainException refused(String detail) {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, detail);
  }
}
