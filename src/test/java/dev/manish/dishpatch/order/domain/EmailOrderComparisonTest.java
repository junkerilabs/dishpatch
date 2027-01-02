package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.order.domain.EmailOrderComparison.Entry;
import dev.manish.dishpatch.pricing.OrderChannel;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One order taken away, one doubled and one changed on purpose (KAN-443). */
class EmailOrderComparisonTest {

  private static final Instant FROM = Instant.parse("2027-01-04T05:00:00Z");
  private static final Instant TO = Instant.parse("2027-01-05T05:00:00Z");

  @Test
  void aDayWithOneRemovedOneDoubledAndOneChanged_showsAllThree() {
    Entry same = order("1", 600);
    Entry removed = order("2", 1_200);
    Entry changed = order("3", 1_800);
    Entry doubled = order("1-again", 660);
    Entry other =
        new Entry(OrderChannel.GRUBHUB, "3", "3", changed.placedAt(), 2, new BigDecimal("9.90"));

    EmailOrderComparison found =
        EmailOrderComparison.of(
            FROM,
            TO,
            List.of(same, removed, changed),
            List.of(same, doubled, other, with(changed)));

    assertThat(found.read()).isEqualTo(3);
    assertThat(found.missing()).containsExactly(removed);
    assertThat(found.extra()).containsExactly(doubled, other);
    assertThat(found.different()).containsExactly(with(changed));
  }

  @Test
  void orderNearMidnight_isNotTakenForMissing_whenItsTimesDiffer() {
    Entry emailed = order("1", 30);
    Entry here =
        new Entry(OrderChannel.DOORDASH, "1", "1", FROM.minusSeconds(5), 2, emailed.total());
    Entry ofTheNextDay = order("2", 86_400);

    EmailOrderComparison found =
        EmailOrderComparison.of(FROM, TO, List.of(emailed, ofTheNextDay), List.of(here));

    assertThat(found).isEqualTo(new EmailOrderComparison(1, List.of(), List.of(), List.of()));
  }

  @Test
  void total_isComparedAsAnAmount() {
    Entry emailed = order("1", 30);
    Entry here =
        new Entry(OrderChannel.DOORDASH, "1", "1", emailed.placedAt(), 2, new BigDecimal("12.5"));

    assertThat(EmailOrderComparison.of(FROM, TO, List.of(emailed), List.of(here)).different())
        .isEmpty();
  }

  private static Entry order(String id, int secondsAfter) {
    return new Entry(
        OrderChannel.DOORDASH, id, id, FROM.plusSeconds(secondsAfter), 2, new BigDecimal("12.50"));
  }

  private static Entry with(Entry order) {
    return new Entry(
        order.channel(),
        order.externalId(),
        order.number(),
        order.placedAt(),
        order.dishes() + 1,
        order.total());
  }
}
