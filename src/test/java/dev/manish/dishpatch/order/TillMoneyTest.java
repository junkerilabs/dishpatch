package dev.manish.dishpatch.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The payments that a receipt lists. */
class TillMoneyTest {

  private static final Money NONE = Money.of("0.00", "USD");

  @Test
  void paid_leavesOutWhatWentBack_butNotRefunds() {
    OrderTender cash = tender(OrderTender.Kind.PAYMENT, OrderTender.Type.CASH, "10.00", null);
    OrderTender card = tender(OrderTender.Kind.PAYMENT, OrderTender.Type.CARD, "5.00", null);
    OrderTender undone = tender(OrderTender.Kind.PAYMENT, OrderTender.Type.GRUBHUB, "4.00", null);
    TillMoney money =
        new TillMoney(
            List.of(
                cash,
                card,
                undone,
                back(cash, "3.00", true),
                back(card, "5.00", false),
                back(undone, "4.00", true)),
            NONE,
            NONE);

    assertThat(money.paid())
        .extracting(TillMoney.Paid::words, paid -> paid.amount().amount().toPlainString())
        .containsExactly(tuple("Cash", "7.00"), tuple("Card", "5.00"));
  }

  @Test
  void words_nameTheWayToPay() {
    assertThat(
            List.of(
                words(OrderTender.Type.CARD, "4242"),
                words(OrderTender.Type.GIFT_CARD, "C6WN"),
                words(OrderTender.Type.CASH, null),
                words(OrderTender.Type.GRUBHUB, "#8F3A"),
                words(OrderTender.Type.DOORDASH, null),
                words(OrderTender.Type.UBER_EATS, null),
                words(OrderTender.Type.CUSTOM_TENDER, null)))
        .containsExactly(
            "Card 4242",
            "Gift card C6WN",
            "Cash",
            "Grubhub",
            "DoorDash",
            "Uber Eats",
            "House account");
  }

  private static String words(OrderTender.Type type, String reference) {
    OrderTender tender = tender(OrderTender.Kind.PAYMENT, type, "1.00", reference);
    return new TillMoney.Paid(tender, tender.amount()).words();
  }

  private static OrderTender tender(
      OrderTender.Kind kind, OrderTender.Type type, String amount, String reference) {
    return new OrderTender(
        UUID.randomUUID(),
        kind,
        type,
        type == OrderTender.Type.CUSTOM_TENDER ? Optional.of("House account") : Optional.empty(),
        Money.of(amount, "USD"),
        NONE,
        Optional.empty(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        Optional.empty(),
        Optional.ofNullable(reference),
        Instant.EPOCH,
        Optional.empty(),
        false,
        Money.of(amount, "USD"),
        Map.of(),
        Optional.empty(),
        Optional.empty());
  }

  private static OrderTender back(OrderTender payment, String amount, boolean difference) {
    return new OrderTender(
        UUID.randomUUID(),
        OrderTender.Kind.REFUND,
        payment.type(),
        Optional.empty(),
        Money.of(amount, "USD"),
        NONE,
        Optional.empty(),
        UUID.randomUUID(),
        UUID.randomUUID(),
        Optional.empty(),
        Optional.empty(),
        Instant.EPOCH,
        Optional.of(payment.id()),
        difference,
        NONE,
        Map.of(),
        Optional.empty(),
        Optional.empty());
  }
}
