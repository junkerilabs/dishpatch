package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.order.LineService;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.pricing.LineDiscount;
import dev.manish.dishpatch.printing.domain.Dropoff;
import dev.manish.dishpatch.printing.domain.DueTime;
import dev.manish.dishpatch.printing.domain.Fulfillment;
import dev.manish.dishpatch.printing.domain.PaymentState;
import dev.manish.dishpatch.printing.domain.PrintableItem;
import dev.manish.dishpatch.printing.domain.PrintableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderDocumentsTest {

  private static final ZoneId ZONE = ZoneId.of("America/Chicago");
  private static final Instant PLACED = Instant.parse("2026-12-19T23:10:00Z");
  private static final Optional<String> NAME = Optional.of("Ana Silva");
  private static final Optional<String> PAID_BY = Optional.of("online");
  private static final DueTime DUE = new DueTime.At(Instant.parse("2026-12-19T23:40:00Z"));

  @Test
  void from_guestPickup_copiesTheOrderAsPlaced() {
    OrderView order =
        order(
            Optional.of(new OrderView.Guest("Ana Silva", "ana@example.com", "+12175550123")),
            Optional.empty(),
            OrderView.Payment.PAID,
            money("0.00"));

    PrintableOrder document =
        OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    assertThat(document.orderNumber()).isEqualTo("DT-1042");
    assertThat(document.fulfillment()).isEqualTo(Fulfillment.PICKUP);
    assertThat(document.channel()).isEqualTo("website");
    assertThat(document.placedAt()).isEqualTo(PLACED);
    assertThat(document.due()).isEqualTo(DUE);
    assertThat(document.zone()).isEqualTo(ZONE);
    assertThat(document.locale()).isEqualTo(Locale.US);
    assertThat(document.currency()).isEqualTo(Currency.getInstance("USD"));
    assertThat(document.customer())
        .isEqualTo(new PrintableOrder.Customer("Ana Silva", "+12175550123"));
    assertThat(document.delivery()).isEqualTo(PrintableOrder.Delivery.NONE);
    assertThat(document.notes()).isEqualTo("Ring the bell");
    assertThat(document.paymentState()).isEqualTo(PaymentState.PAID);
    assertThat(document.items())
        .containsExactly(
            new PrintableItem(
                "Pad Thai",
                2,
                new BigDecimal("13.50"),
                List.of(
                    new PrintableItem.AddOn("Protein", "Chicken", new BigDecimal("2.00")),
                    new PrintableItem.AddOn("Allergies", "No peanuts", BigDecimal.ZERO)),
                "Extra spicy"),
            new PrintableItem("Spring Rolls", 1, new BigDecimal("6.00"), List.of(), ""));
    assertThat(document.totals())
        .isEqualTo(
            new PrintableOrder.Totals(
                new BigDecimal("33.00"),
                new BigDecimal("0.00"),
                new BigDecimal("1.00"),
                new BigDecimal("1.00"),
                new BigDecimal("0.50"),
                new BigDecimal("2.72"),
                new BigDecimal("3.30"),
                new BigDecimal("4.00"),
                new BigDecimal("38.92"),
                new BigDecimal("0.00")));
  }

  @Test
  void from_orderToEatIn_keepsItsKindAndLabel() {
    OrderView pickup =
        order(
            Optional.of(new OrderView.Guest("Ana Silva", "ana@example.com", "+12175550123")),
            Optional.empty(),
            OrderView.Payment.CASH_DUE,
            money("0.00"));
    OrderView forHere =
        new OrderView(
            pickup.id(),
            pickup.locationId(),
            pickup.orderNumber(),
            pickup.status(),
            pickup.placedAt(),
            pickup.requestedTime(),
            pickup.kitchenAt(),
            pickup.catering(),
            pickup.customerId(),
            pickup.guest(),
            pickup.deliveryAddress(),
            pickup.lines(),
            pickup.totals(),
            pickup.payment(),
            pickup.specialInstructions(),
            pickup.source(),
            dev.manish.dishpatch.pricing.Fulfillment.FOR_HERE,
            Optional.of("Table 12"),
            Optional.empty());

    PrintableOrder document =
        OrderDocuments.from(forHere, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    assertThat(document.fulfillment()).isEqualTo(Fulfillment.FOR_HERE);
    assertThat(document.label()).isEqualTo("Table 12");
    assertThat(document.dueText()).get().asString().startsWith("READY BY");
  }

  @Test
  void from_delivery_printsTheAddressInLinesWithTheDriversNote() {
    OrderView withSuite =
        order(
            Optional.empty(),
            Optional.of(
                new OrderView.Address(
                    "12 Elm St", "Apt 4B", "Springfield", "IL", "62704", "US", "Side door")),
            OrderView.Payment.PAID,
            money("0.00"));
    OrderView withoutSuite =
        order(
            Optional.empty(),
            Optional.of(
                new OrderView.Address("12 Elm St", " ", "Springfield", "IL", "62704", "US", "")),
            OrderView.Payment.PAID,
            money("0.00"));

    PrintableOrder document =
        OrderDocuments.from(
            withSuite, Optional.empty(), PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    assertThat(document.fulfillment()).isEqualTo(Fulfillment.DELIVERY);
    assertThat(document.delivery())
        .isEqualTo(
            new PrintableOrder.Delivery(
                List.of("12 Elm St", "Apt 4B", "Springfield, IL 62704"),
                Dropoff.UNSPECIFIED,
                "Side door"));
    assertThat(
            OrderDocuments.from(
                    withoutSuite, Optional.empty(), PAID_BY, Optional.empty(), ZONE, Locale.US, DUE)
                .delivery()
                .addressLines())
        .containsExactly("12 Elm St", "Springfield, IL 62704");
  }

  /** An account's phone number is not the order's, so only the name prints (KAN-290). */
  @Test
  void from_signedInCustomer_printsTheirName() {
    OrderView order =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.PAID, money("0.00"));

    assertThat(
            OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE)
                .customer())
        .isEqualTo(new PrintableOrder.Customer("Ana Silva", ""));
  }

  @Test
  void from_deletedCustomer_printsNothingAboutThem() {
    OrderView signedIn =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.PAID, money("0.00"));
    OrderView guest =
        order(
            Optional.of(
                new OrderView.Guest(
                    CustomerIdentity.ERASED_NAME,
                    "deleted@deleted.invalid",
                    CustomerIdentity.ERASED_PHONE)),
            Optional.empty(),
            OrderView.Payment.PAID,
            money("0.00"));

    for (OrderView order : List.of(signedIn, guest)) {
      assertThat(
              OrderDocuments.from(
                      order, Optional.empty(), PAID_BY, Optional.empty(), ZONE, Locale.US, DUE)
                  .customer())
          .isEqualTo(new PrintableOrder.Customer("", ""));
    }
  }

  @Test
  void from_refundedOrder_carriesTheRefundAndTheRefundedStamp() {
    OrderView order =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.REFUNDED, money("37.42"));

    PrintableOrder document =
        OrderDocuments.from(
            order, Optional.empty(), PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    assertThat(document.totals().refunded()).isEqualByComparingTo("37.42");
    assertThat(document.paymentState()).isEqualTo(PaymentState.REFUNDED);
  }

  @ParameterizedTest
  @CsvSource({
    "PAID, PAID",
    "AWAITING_CARD_PAYMENT, PENDING",
    "CASH_DUE, COLLECT_CASH",
    "PARTIALLY_REFUNDED, REFUNDED",
    "REFUNDED, REFUNDED"
  })
  void from_eachPaymentState_stampsWhatStaffMustDo(OrderView.Payment payment, PaymentState stamp) {
    OrderView order = order(Optional.empty(), Optional.empty(), payment, money("0.00"));

    assertThat(
            OrderDocuments.from(
                    order, Optional.empty(), PAID_BY, Optional.empty(), ZONE, Locale.US, DUE)
                .paymentState())
        .isEqualTo(stamp);
  }

  @ParameterizedTest
  @CsvSource({
    "online, PAID, Paid online",
    "online, REFUNDED, Paid online",
    "online, AWAITING_CARD_PAYMENT, Online",
    "cash at till, PAID, Cash",
    "card at till, PAID, Card",
    "cash on pickup, CASH_DUE, Cash on pickup"
  })
  void from_eachPaymentMethod_saysHowItIsPaid(
      String method, OrderView.Payment payment, String printed) {
    OrderView order = order(Optional.empty(), Optional.empty(), payment, money("0.00"));

    assertThat(
            OrderDocuments.from(
                    order, NAME, Optional.of(method), Optional.empty(), ZONE, Locale.US, DUE)
                .paidWith())
        .isEqualTo(printed);
  }

  @Test
  void ofPayment_forDishes_hasTheirShareOfEachAmount_toTheCent() {
    OrderView order =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.CASH_DUE, money("0.00"));
    PrintableOrder whole =
        OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    PrintableOrder own =
        OrderDocuments.ofPayment(
            whole, order, paid("16.29", "2.00", Map.of(order.lines().getFirst().id(), 1)));

    assertThat(own.items())
        .extracting(PrintableItem::name, PrintableItem::quantity)
        .containsExactly(tuple("Pad Thai", 1));
    assertThat(own.paymentState()).isEqualTo(PaymentState.PAID);
    assertThat(own.paidWith()).isEqualTo("Card 4242");
    assertThat(own.payments()).isEqualTo(PrintableOrder.Payments.NONE);
    assertThat(own.totals())
        .isEqualTo(
            new PrintableOrder.Totals(
                new BigDecimal("13.50"),
                new BigDecimal("0.00"),
                new BigDecimal("0.41"),
                new BigDecimal("0.41"),
                new BigDecimal("0.20"),
                new BigDecimal("1.12"),
                new BigDecimal("1.35"),
                new BigDecimal("2.00"),
                new BigDecimal("16.29"),
                BigDecimal.ZERO));
  }

  @Test
  void ofPayment_forAnAmount_hasTheWholeOrder_andOnlyThatPayment() {
    OrderView order =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.CASH_DUE, money("0.00"));
    PrintableOrder whole =
        OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    PrintableOrder own = OrderDocuments.ofPayment(whole, order, paid("10.00", "0.00", Map.of()));

    assertThat(own.items()).isEqualTo(whole.items());
    assertThat(own.totals()).isEqualTo(whole.totals());
    assertThat(own.paymentState()).isEqualTo(PaymentState.PAID);
    assertThat(own.payments().paid())
        .containsExactly(new PrintableOrder.Paid("Card 4242", new BigDecimal("10.00")));
    assertThat(own.payments().due()).isZero();
  }

  /** Visa 4242 fits beside its amount; a longer brand gives way to the card's digits. */
  @ParameterizedTest
  @CsvSource({
    "Visa 4242, Visa 4242",
    "Mastercard 4444, Card 4444",
    "American express 1005, Card 1005"
  })
  void ofPayment_onReader_keepsTheDigitsAndNamesTheChip(String card, String printed) {
    OrderView order =
        order(Optional.empty(), Optional.empty(), OrderView.Payment.CASH_DUE, money("0.00"));
    PrintableOrder whole =
        OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);
    TillMoney.Paid paid =
        paid(OrderTender.Type.CARD_READER, card, Optional.of("AID A0000000031010"));

    assertThat(OrderDocuments.ofPayment(whole, order, paid).payments().paid())
        .containsExactly(
            new PrintableOrder.Paid(
                printed, new BigDecimal("10.00"), Optional.empty(), "AID A0000000031010"));
  }

  /**
   * One of two Pad Thai is free, and the rolls cost a third less, so the rest is shared by 17.50.
   */
  @Test
  void dishesWithTheirOwnDiscount_keepItOnEachGuestsReceipt() {
    OrderView order =
        order(
            Optional.empty(),
            Optional.empty(),
            OrderView.Payment.CASH_DUE,
            money("0.00"),
            Optional.of(off("13.50", LineDiscount.Kind.FREE, null)),
            Optional.of(off("2.00", LineDiscount.Kind.PRICE, "4.00")));
    PrintableOrder whole =
        OrderDocuments.from(order, NAME, PAID_BY, Optional.empty(), ZONE, Locale.US, DUE);

    assertThat(whole.items())
        .extracting(item -> item.off().words())
        .containsExactly("Free (1 of 2)", "Special price");

    PrintableOrder own =
        OrderDocuments.ofPayment(
            whole, order, paid("5.33", "0.00", Map.of(order.lines().getLast().id(), 1)));

    assertThat(own.items().getFirst().off().amount()).isEqualByComparingTo("2.00");
    assertThat(own.totals().subtotal()).isEqualByComparingTo("6.00");
    // Theirs came off their rolls: the order had nothing else.
    assertThat(own.totals().discount()).isEqualByComparingTo("2.00");
    assertThat(own.totals().total()).isEqualByComparingTo("5.33");
    assertThat(
            own.totals()
                .subtotal()
                .subtract(own.totals().discount())
                .add(own.totals().deliveryFee())
                .add(own.totals().restaurantFee())
                .add(own.totals().serviceFee())
                .add(own.totals().creditCardSurcharge())
                .add(own.totals().tax()))
        .isEqualByComparingTo("5.33");
  }

  /** What came off a dish by itself stands under it by its name (KAN-519). */
  @Test
  void dishWithAnAutomaticDiscount_namesIt() {
    OrderView.Line burger =
        new OrderView.Line(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "Burger",
            2,
            0,
            new BigDecimal("9.50"),
            new BigDecimal("19.00"),
            List.of(),
            "",
            Optional.empty(),
            Optional.empty(),
            LineService.NONE,
            Optional.empty(),
            Optional.of(
                new OrderView.AutomaticOff("Buy one, get one", new BigDecimal("9.50"), 1, false)));

    PrintableItem.Off off = OrderDocuments.item(burger).off();

    assertThat(off.words()).isEqualTo("Buy one, get one");
    assertThat(off.amount()).isEqualByComparingTo("9.50");
  }

  private static OrderView.LineOff off(String amount, LineDiscount.Kind kind, String value) {
    return new OrderView.LineOff(
        new BigDecimal(amount),
        kind,
        value == null ? null : new BigDecimal(value),
        1,
        "COMPLAINT",
        null);
  }

  private static TillMoney.Paid paid(String amount, String tip, Map<UUID, Integer> items) {
    return paid(OrderTender.Type.CARD, "4242", Optional.empty(), amount, tip, items);
  }

  private static TillMoney.Paid paid(
      OrderTender.Type type, String reference, Optional<String> application) {
    return paid(type, reference, application, "10.00", "0.00", Map.of());
  }

  private static TillMoney.Paid paid(
      OrderTender.Type type,
      String reference,
      Optional<String> application,
      String amount,
      String tip,
      Map<UUID, Integer> items) {
    return new TillMoney.Paid(
        new OrderTender(
            UUID.randomUUID(),
            OrderTender.Kind.PAYMENT,
            type,
            Optional.empty(),
            money(amount),
            money(tip),
            Optional.empty(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            Optional.empty(),
            Optional.of(reference),
            application,
            PLACED,
            Optional.empty(),
            false,
            money(amount),
            items,
            Optional.empty(),
            Optional.empty()),
        money(amount));
  }

  private static OrderView order(
      Optional<OrderView.Guest> guest,
      Optional<OrderView.Address> address,
      OrderView.Payment payment,
      Money refunded) {
    return order(guest, address, payment, refunded, Optional.empty(), Optional.empty());
  }

  private static OrderView order(
      Optional<OrderView.Guest> guest,
      Optional<OrderView.Address> address,
      OrderView.Payment payment,
      Money refunded,
      Optional<OrderView.LineOff> padThai,
      Optional<OrderView.LineOff> rolls) {
    BigDecimal off =
        Stream.of(padThai, rolls)
            .flatMap(Optional::stream)
            .map(OrderView.LineOff::amount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    return new OrderView(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "DT-1042",
        OrderStatus.PENDING,
        PLACED,
        Optional.empty(),
        Optional.empty(),
        false,
        guest.isPresent() ? Optional.empty() : Optional.of(UUID.randomUUID()),
        guest,
        address,
        List.of(
            new OrderView.Line(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Pad Thai",
                2,
                0,
                new BigDecimal("13.50"),
                new BigDecimal("27.00"),
                List.of(
                    new OrderView.Modifier(
                        UUID.randomUUID(), "Protein", "Chicken", new BigDecimal("2.00")),
                    new OrderView.Modifier(
                        UUID.randomUUID(), "Allergies", "No peanuts", BigDecimal.ZERO)),
                "Extra spicy",
                Optional.empty(),
                Optional.empty(),
                LineService.NONE,
                padThai,
                Optional.empty()),
            new OrderView.Line(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Spring Rolls",
                1,
                0,
                new BigDecimal("6.00"),
                new BigDecimal("6.00"),
                List.of(),
                "",
                Optional.empty(),
                Optional.empty(),
                LineService.NONE,
                rolls,
                Optional.empty())),
        new OrderView.Totals(
            money("33.00"),
            off.signum() > 0 ? new Money(off, Currency.getInstance("USD")) : money("3.30"),
            money("2.72"),
            money("1.00"),
            money("1.00"),
            money("0.50"),
            money("0.00"),
            money("4.00"),
            money("38.92"),
            refunded),
        payment,
        "Ring the bell",
        OrderSource.WEBSITE,
        address.isPresent()
            ? dev.manish.dishpatch.pricing.Fulfillment.DELIVERY
            : dev.manish.dishpatch.pricing.Fulfillment.PICKUP,
        Optional.empty(),
        Optional.empty());
  }

  private static Money money(String amount) {
    return Money.of(amount, "USD");
  }
}
