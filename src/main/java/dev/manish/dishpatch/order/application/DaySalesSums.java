package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.DaySales;
import dev.manish.dishpatch.order.DaySales.Dish;
import dev.manish.dishpatch.order.DaySales.NotSent;
import dev.manish.dishpatch.order.DaySales.Part;
import dev.manish.dishpatch.order.DaySales.Payment;
import dev.manish.dishpatch.order.DaySales.Seller;
import dev.manish.dishpatch.order.DaySales.TakenOff;
import dev.manish.dishpatch.order.DaySales.Tips;
import dev.manish.dishpatch.order.DaySalesReports;
import dev.manish.dishpatch.order.domain.RemovedOfflineOrder;
import dev.manish.dishpatch.order.domain.TakenOffDish;
import dev.manish.dishpatch.order.infrastructure.DaySalesQueries;
import dev.manish.dishpatch.order.infrastructure.DaySalesQueries.PartRow;
import dev.manish.dishpatch.order.infrastructure.DaySalesQueries.Scope;
import dev.manish.dishpatch.order.infrastructure.RemovedOfflineOrderRepository;
import dev.manish.dishpatch.order.infrastructure.TakenOffDishRepository;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.timeclock.DeclaredTips;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Adds up a location's day for its tills (KAN-496). */
@Service
class DaySalesSums implements DaySalesReports {

  private final DaySalesQueries queries;
  private final TakenOffDishRepository takenOff;
  private final RemovedOfflineOrderRepository notSent;
  private final DeclaredTips declaredTips;
  private final LocationProfiles locations;
  private final CustomerContacts people;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param queries sums the orders
   * @param takenOff what came off orders that the kitchen had
   * @param notSent what tills took without a connection and gave up
   * @param declaredTips the cash tips that staff said they got
   * @param locations the location's time zone and currency
   * @param people the names of whoever took the orders
   * @param clock what is today
   */
  DaySalesSums(
      DaySalesQueries queries,
      TakenOffDishRepository takenOff,
      RemovedOfflineOrderRepository notSent,
      DeclaredTips declaredTips,
      LocationProfiles locations,
      CustomerContacts people,
      Clock clock) {
    this.queries = queries;
    this.takenOff = takenOff;
    this.notSent = notSent;
    this.declaredTips = declaredTips;
    this.locations = locations;
    this.people = people;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public DaySales of(UUID locationId, Optional<LocalDate> day, Optional<UUID> person) {
    LocationProfile location =
        locations
            .find(locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
    Instant now = clock.instant();
    LocalDate date = day.orElseGet(() -> now.atZone(location.timeZone()).toLocalDate());
    Currency currency = location.currency();
    Scope scope =
        new Scope(
            locationId,
            currency.getCurrencyCode(),
            date.atStartOfDay(location.timeZone()).toInstant(),
            date.plusDays(1).atStartOfDay(location.timeZone()).toInstant(),
            person.orElse(null));
    List<PartRow> rows = queries.parts(scope);
    List<TakenOffDish> off =
        takenOff.findTakenOff(locationId, scope.from(), scope.to()).stream()
            .filter(dish -> person.isEmpty() || person.equals(dish.getTakenOffBy()))
            .toList();
    List<RemovedOfflineOrder> givenUp =
        notSent.findTaken(locationId, scope.from(), scope.to()).stream()
            .filter(order -> person.isEmpty() || person.get().equals(order.getRemovedBy()))
            .toList();
    Map<UUID, BigDecimal> cash =
        declaredTips.of(locationId, scope.from(), scope.to()).entrySet().stream()
            .filter(each -> person.isEmpty() || person.get().equals(each.getKey()))
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    Map<UUID, String> names = names(rows, off, givenUp, cash.keySet(), person);
    return new DaySales(
        locationId,
        date,
        now,
        person.map(id -> names.getOrDefault(id, "")),
        sum(rows, currency),
        grouped(
            rows,
            currency,
            row -> new SellerKey(row.takenBy(), row.channel()),
            (key, part) ->
                new Seller(key.person(), key.person().map(names::get), key.channel(), part),
            Seller::part),
        grouped(
            rows,
            currency,
            row -> new PaymentKey(row.paymentMethod(), row.customTender()),
            (key, part) -> new Payment(key.method(), key.name(), part),
            Payment::part),
        queries.dishes(scope).stream()
            .map(dish ->
                new Dish(
                    dish.itemId(), dish.name(), dish.sold(), new Money(dish.foodSales(), currency)))
            .toList(),
        off.stream()
            .map(dish ->
                new TakenOff(
                    dish.getTakenOffAt(),
                    dish.getOrderNumber(),
                    dish.getDish(),
                    dish.getQuantity(),
                    dish.getAmount(),
                    dish.getTakenOffBy().map(names::get),
                    dish.getApprovedBy().map(names::get),
                    dish.getReason()))
            .toList(),
        tips(rows, cash, names, currency),
        givenUp.stream()
            .map(order ->
                new NotSent(
                    order.getTakenAt(),
                    order.getNumber(),
                    order.getTotal(),
                    order.getCashTaken(),
                    Optional.ofNullable(names.get(order.getRemovedBy())),
                    order.getRefusal()))
            .toList());
  }

  /** The tips on orders by who took them, each with the cash that they declared. */
  private static List<Tips> tips(
      List<PartRow> rows, Map<UUID, BigDecimal> cash, Map<UUID, String> names, Currency currency) {
    Map<SellerKey, BigDecimal> onOrders = new HashMap<>();
    rows.stream()
        .filter(row -> row.tips().signum() > 0)
        .forEach(row ->
            onOrders.merge(
                new SellerKey(row.takenBy(), row.channel()), row.tips(), BigDecimal::add));
    cash.keySet()
        .forEach(person ->
            onOrders.putIfAbsent(
                new SellerKey(Optional.of(person), OrderChannel.TILL), BigDecimal.ZERO));
    return onOrders.entrySet().stream()
        .map(each ->
            new Tips(
                each.getKey().person(),
                each.getKey().person().map(names::get),
                each.getKey().channel(),
                new Money(each.getValue(), currency),
                each.getKey().person().map(cash::get).map(amount -> new Money(amount, currency))))
        .sorted(
            Comparator.comparing((Tips tips) -> tips.total().amount())
                .reversed()
                .thenComparing(tips -> tips.name().orElse("")))
        .toList();
  }

  private Map<UUID, String> names(
      List<PartRow> rows,
      List<TakenOffDish> off,
      List<RemovedOfflineOrder> givenUp,
      Set<UUID> tipped,
      Optional<UUID> person) {
    Set<UUID> ids = new HashSet<>(tipped);
    off.forEach(dish -> {
      dish.getTakenOffBy().ifPresent(ids::add);
      dish.getApprovedBy().ifPresent(ids::add);
    });
    givenUp.forEach(order -> ids.add(order.getRemovedBy()));
    rows.forEach(row -> row.takenBy().ifPresent(ids::add));
    person.ifPresent(ids::add);
    return ids.isEmpty()
        ? Map.of()
        : people.people(ids).entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, found -> found.getValue().name()));
  }

  /** The rows that share a key, added up, the largest sales first. */
  private static <K, T> List<T> grouped(
      List<PartRow> rows,
      Currency currency,
      Function<PartRow, K> by,
      BiFunction<K, Part, T> of,
      Function<T, Part> part) {
    return rows.stream().collect(Collectors.groupingBy(by)).entrySet().stream()
        .map(group -> of.apply(group.getKey(), sum(group.getValue(), currency)))
        .sorted(
            Comparator.comparing((T made) -> part.apply(made).sales().amount())
                .thenComparingInt(made -> part.apply(made).orders())
                .reversed())
        .toList();
  }

  private static Part sum(List<PartRow> rows, Currency currency) {
    Money nothing = new Money(BigDecimal.ZERO, currency);
    return rows.stream()
        .map(row ->
            new Part(
                row.orders(),
                new Money(row.sales(), currency),
                new Money(row.foodSales(), currency),
                new Money(row.refunded(), currency)))
        .reduce(new Part(0, nothing, nothing, nothing), Part::plus);
  }

  private record SellerKey(Optional<UUID> person, OrderChannel channel) {}

  private record PaymentKey(String method, Optional<String> name) {}
}
