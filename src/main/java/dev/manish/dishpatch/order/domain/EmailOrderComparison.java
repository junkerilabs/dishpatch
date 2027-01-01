package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.pricing.OrderChannel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The orders that were read in emails, beside those that are here (KAN-443).
 *
 * @param read how many orders of that time the emails brought
 * @param missing in an email and not here
 * @param extra here and in no email, such as one that came in a second time
 * @param different with other dishes or another total here, as they are here
 */
public record EmailOrderComparison(
    int read, List<Entry> missing, List<Entry> extra, List<Entry> different) {

  /**
   * Compares them.
   *
   * @param from orders placed from then on count
   * @param to and only those placed before then
   * @param emailed what the emails say, also of orders placed a little earlier or later
   * @param here what is here, also placed a little earlier or later
   * @return what doesn't match, in the order it was placed
   */
  public static EmailOrderComparison of(
      Instant from, Instant to, List<Entry> emailed, List<Entry> here) {
    Predicate<Entry> then = one -> !one.placedAt().isBefore(from) && one.placedAt().isBefore(to);
    Map<Key, Entry> known =
        here.stream().collect(Collectors.toMap(Entry::key, Function.identity()));
    Set<Key> named = emailed.stream().map(Entry::key).collect(Collectors.toUnmodifiableSet());
    List<Entry> ofThen = emailed.stream().filter(then).toList();
    return new EmailOrderComparison(
        ofThen.size(),
        ofThen.stream().filter(one -> !known.containsKey(one.key())).toList(),
        here.stream().filter(then).filter(one -> !named.contains(one.key())).toList(),
        ofThen.stream()
            .flatMap(
                one -> Stream.ofNullable(known.get(one.key())).filter(Predicate.not(one::isAlike)))
            .toList());
  }

  /**
   * One order.
   *
   * @param channel where it was made
   * @param externalId its id there
   * @param number its number there, as people see it
   * @param placedAt when it was made
   * @param dishes how many dishes it has
   * @param total what the guest pays
   */
  public record Entry(
      OrderChannel channel,
      String externalId,
      String number,
      Instant placedAt,
      int dishes,
      BigDecimal total) {

    private Key key() {
      return new Key(channel, externalId);
    }

    private boolean isAlike(Entry other) {
      return dishes == other.dishes && total.compareTo(other.total) == 0;
    }
  }

  private record Key(OrderChannel channel, String externalId) {}
}
