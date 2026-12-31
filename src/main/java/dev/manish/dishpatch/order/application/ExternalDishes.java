package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.menu.KitchenRouting;
import dev.manish.dishpatch.menu.KitchenRouting.Station;
import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.order.application.ExternalOrders.SentLine;
import dev.manish.dishpatch.order.domain.NewOrderLine;
import dev.manish.dishpatch.pricing.PricedLine;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Finds the dishes of an order that was made elsewhere on the location's own menu, by name, so the
 * reports count them together and the right station makes them (KAN-438). A dish that is not on the
 * menu goes to the station that the other place named, or to expo alone; none is ever refused.
 */
@Component
class ExternalDishes {

  private final OrderableMenu menu;
  private final KitchenRouting kitchen;

  /**
   * Creates the lookup.
   *
   * @param menu the dishes staff can sell at a location
   * @param kitchen says which stations a location has and which makes each dish
   */
  ExternalDishes(OrderableMenu menu, KitchenRouting kitchen) {
    this.menu = menu;
    this.kitchen = kitchen;
  }

  /**
   * The lines to write.
   *
   * @param locationId the location
   * @param sent the lines as they were sent
   * @param priced the same lines with their prices
   * @return the lines, in the same order
   */
  List<NewOrderLine> lines(UUID locationId, List<SentLine> sent, List<PricedLine> priced) {
    if (sent.isEmpty()) {
      return List.of();
    }
    Map<String, List<OrderableMenu.Item>> byName =
        menu.staffItems(locationId).values().stream()
            .collect(Collectors.groupingBy(item -> key(item.name())));
    List<Optional<OrderableMenu.Item>> items =
        sent.stream()
            .map(line -> closest(byName.getOrDefault(key(line.name()), List.of()), line))
            .toList();
    Map<UUID, UUID> categories = new HashMap<>();
    items.forEach(found -> found.ifPresent(item -> categories.put(item.id(), item.categoryId())));
    Map<UUID, Station> byItem = kitchen.stationsOf(locationId, categories);
    Map<String, Station> byStationName =
        kitchen.stationsAt(locationId).stream()
            .collect(
                Collectors.toMap(
                    station -> key(station.name()), Function.identity(), (one, other) -> one));
    List<NewOrderLine> lines = new ArrayList<>(sent.size());
    for (int i = 0; i < sent.size(); i++) {
      SentLine line = sent.get(i);
      UUID itemId = items.get(i).map(OrderableMenu.Item::id).orElse(null);
      lines.add(
          new NewOrderLine(
              itemId,
              line.name(),
              line.unitPrice(),
              List.of(),
              line.note(),
              priced.get(i),
              Optional.ofNullable(itemId)
                  .map(byItem::get)
                  .or(() -> line.station().map(ExternalDishes::key).map(byStationName::get))));
    }
    return List.copyOf(lines);
  }

  /** Of two dishes with one name, such as lunch and dinner, the one at that price. */
  private static Optional<OrderableMenu.Item> closest(
      List<OrderableMenu.Item> sameName, SentLine line) {
    return sameName.stream()
        .filter(item -> item.price().compareTo(line.unitPrice()) == 0)
        .findFirst()
        .or(() -> sameName.stream().findFirst());
  }

  /** Names match whatever their case and spacing. */
  private static String key(String name) {
    return name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
  }
}
