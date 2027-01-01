package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.domain.NewOrderLine;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedLine;
import dev.manish.dishpatch.shared.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.stereotype.Component;

/** Snapshots checked lines for an order, with the kitchen station that makes each dish now. */
@Component
class NewLines {

  private final KitchenRouting kitchen;

  /**
   * Creates the snapshots.
   *
   * @param kitchen says which station makes each dish
   */
  NewLines(KitchenRouting kitchen) {
    this.kitchen = kitchen;
  }

  /**
   * The lines of an order being placed.
   *
   * @param locationId the location
   * @param checked the lines with their names and prices
   * @param priced the same lines as the pricing calculator priced them
   * @return the lines to write
   */
  List<NewOrderLine> of(UUID locationId, List<CheckedCart.Line> checked, List<PricedLine> priced) {
    Map<UUID, Station> stations = stations(locationId, checked);
    List<NewOrderLine> lines = new ArrayList<>();
    for (int i = 0; i < checked.size(); i++) {
      CheckedCart.Line line = checked.get(i);
      lines.add(
          new NewOrderLine(
              line.itemId(),
              line.itemName(),
              line.itemPrice().amount(),
              line.choices().stream()
                  .map(choice ->
                      new NewOrderLine.Modifier(
                          choice.choiceId(),
                          choice.groupName(),
                          choice.choiceName(),
                          choice.priceDelta().amount()))
                  .toList(),
              line.specialInstructions(),
              priced.get(i),
              Optional.ofNullable(line.itemId()).map(stations::get)));
    }
    return lines;
  }

  /**
   * Lines to add to an order that is priced again with them, so they have no share of its discount
   * and tax yet.
   *
   * @param locationId the location
   * @param checked the lines with their names and prices
   * @return the lines to write
   */
  List<NewOrderLine> toAdd(UUID locationId, List<CheckedCart.Line> checked) {
    return of(
        locationId,
        checked,
        checked.stream().map(CheckedCart.Line::priceLine).map(NewLines::unshared).toList());
  }

  /**
   * The lines with how each is served.
   *
   * @param lines the lines
   * @param served how each is served, in the same order
   * @return the lines to write
   */
  static List<NewOrderLine> served(List<NewOrderLine> lines, List<LineService> served) {
    return IntStream.range(0, lines.size())
        .mapToObj(i -> lines.get(i).served(served.get(i)))
        .toList();
  }

  private static PricedLine unshared(PriceLine line) {
    Money total = line.lineTotal();
    Money none = Money.zero(total.currency());
    return new PricedLine(line.unitPrice(), line.quantity(), total, none, none);
  }

  /** Where the kitchen makes each dish now; a later menu change does not move the order. */
  private Map<UUID, Station> stations(UUID locationId, List<CheckedCart.Line> checked) {
    Map<UUID, UUID> categories = new HashMap<>();
    checked.stream()
        .filter(line -> line.itemId() != null)
        .forEach(line -> categories.put(line.itemId(), line.categoryId()));
    return kitchen.stationsOf(locationId, categories);
  }
}
