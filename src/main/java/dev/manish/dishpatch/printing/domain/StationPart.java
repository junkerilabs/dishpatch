package dev.manish.dishpatch.printing.domain;

import java.util.List;

/**
 * The part of an order that a station's kitchen ticket prints (KAN-389).
 *
 * @param stationNames the stations it is for, such as "Grill, Fryer"; empty when it has only dishes
 *     that no station makes
 * @param items what they make
 * @param unassigned dishes that no station makes, which no other printer prints either
 */
public record StationPart(
    String stationNames, List<PrintableItem> items, List<PrintableItem> unassigned) {

  /** Copies the items. */
  public StationPart {
    items = List.copyOf(items);
    unassigned = List.copyOf(unassigned);
  }
}
