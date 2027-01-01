package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.infrastructure.KitchenTicketRows.Standing;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Works out where tickets stand after one is moved (KAN-454). A ticket stands by the time its
 * kitchen starts it, in milliseconds, so one that comes in later still goes to the end.
 */
final class BoardPlaces {

  /** Room for the next ticket, in milliseconds. */
  private static final double STEP = 1;

  /** Two tickets closer than this have no room for one between them. */
  private static final double NO_ROOM = 0.01;

  private BoardPlaces() {}

  /**
   * Puts a ticket among others.
   *
   * @param moved the ticket
   * @param others the other tickets, in the order they stand in
   * @param index how many of them come before it
   * @return the new place of the ticket, and of those behind it that had to make room; empty when
   *     there is no other ticket
   */
  static Map<UUID, Double> moved(UUID moved, List<Standing> others, int index) {
    Map<UUID, Double> places = new LinkedHashMap<>();
    if (others.isEmpty()) {
      return places;
    }
    if (index == 0) {
      places.put(moved, others.getFirst().place() - STEP);
      return places;
    }
    double before = others.get(index - 1).place();
    if (index < others.size() && others.get(index).place() - before >= NO_ROOM) {
      // Right behind the one before it: the next may be for tonight, and what comes in now goes
      // behind this one.
      places.put(moved, before + Math.min(STEP, (others.get(index).place() - before) / 2));
      return places;
    }
    double last = before + STEP;
    places.put(moved, last);
    for (Standing behind : others.subList(index, others.size())) {
      if (behind.place() > last) {
        break;
      }
      last += STEP;
      places.put(behind.orderId(), last);
    }
    return places;
  }
}
