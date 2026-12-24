package dev.manish.dishpatch.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.payment.application.Payouts.Overview;
import dev.manish.dishpatch.payment.application.Payouts.PayoutDetail;
import dev.manish.dishpatch.payment.application.Payouts.PayoutLine;
import dev.manish.dishpatch.payment.application.Payouts.PayoutParts;
import dev.manish.dishpatch.payment.application.Payouts.PayoutSummary;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutEntry;
import dev.manish.dishpatch.payment.domain.PayoutEntry.Kind;
import dev.manish.dishpatch.payment.domain.PayoutStatus;
import dev.manish.dishpatch.payment.infrastructure.DisputeRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository.CardSales;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.payment.infrastructure.SourceOrder;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.AccountBalance;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.Entries;
import dev.manish.dishpatch.payment.infrastructure.StripePayouts.PayoutPage;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PayoutsTest {

  private static final Instant AT = Instant.parse("2027-02-26T12:00:00Z");

  private final UUID location = UUID.randomUUID();
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final StripePayouts stripe = mock(StripePayouts.class);
  private final PaymentRepository payments = mock(PaymentRepository.class);
  private final RefundRepository refunds = mock(RefundRepository.class);
  private final DisputeRepository disputes = mock(DisputeRepository.class);
  private final OrderReferences orders = mock(OrderReferences.class);
  // 03:00 UTC on March 1 is still February in New York.
  private final Payouts payouts =
      new Payouts(
          locations,
          stripe,
          payments,
          refunds,
          disputes,
          orders,
          Clock.fixed(Instant.parse("2027-03-01T03:00:00Z"), ZoneOffset.UTC));

  @BeforeEach
  void saveLocation() {
    when(locations.find(location))
        .thenReturn(
            Optional.of(
                new LocationProfile(
                    location,
                    "Main",
                    new LocationProfiles.Address("1 Main St", "", "New York", "NY", "10001", "US"),
                    "+12125550123",
                    ZoneId.of("America/New_York"),
                    Currency.getInstance("USD"),
                    true)));
  }

  @Test
  void detail_partsAddUpToThePayout_andEachEntryNamesItsOrder() {
    UUID sold = UUID.randomUUID();
    UUID returned = UUID.randomUUID();
    when(stripe.get(location, "po_1")).thenReturn(payout("po_1", "46.86", PayoutStatus.PAID, true));
    when(stripe.entries(location, "po_1", Payouts.MAX_ENTRIES))
        .thenReturn(
            new Entries(
                List.of(
                    entry(Kind.SALE, "ch_1", "42.53", "2.46"),
                    entry(Kind.SALE, "ch_elsewhere", "20.00", "0.88"),
                    entry(Kind.REFUND, "re_1", "-10.00", "-0.25"),
                    entry(Kind.DISPUTE, "dp_1", "-1.00", "0.50"),
                    entry(Kind.FEE, null, "-2.00", "0.00"),
                    entry(Kind.OTHER, null, "0.92", "0.00")),
                false));
    when(payments.findOrdersByChargeIdIn(any())).thenReturn(List.of(new SourceOrder("ch_1", sold)));
    when(refunds.findOrdersByExternalIdIn(any()))
        .thenReturn(List.of(new SourceOrder("re_1", returned)));
    when(disputes.findOrdersByExternalIdIn(any()))
        .thenReturn(List.of(new SourceOrder("dp_1", sold)));
    when(orders.numbersOf(any())).thenReturn(Map.of(sold, "MS-1", returned, "MS-2"));

    PayoutDetail detail = payouts.detail(location, "po_1");

    PayoutParts parts = detail.summary().parts().orElseThrow();
    assertThat(parts)
        .isEqualTo(
            new PayoutParts(
                2, usd("62.53"), usd("-10.00"), usd("-1.00"), usd("-5.59"), usd("0.92")));
    assertThat(
            parts
                .sales()
                .plus(parts.refunds())
                .plus(parts.disputes())
                .plus(parts.fees())
                .plus(parts.other()))
        .isEqualTo(detail.summary().payout().amount());
    assertThat(detail.lines())
        .extracting(line -> line.orderNumber().orElse("none"))
        .containsExactly("MS-1", "none", "MS-2", "MS-1", "none", "none");
    assertThat(detail.lines().getFirst().orderId()).contains(sold);
  }

  @Test
  void detail_madeByHand_hasNoPartsOrEntries() {
    when(stripe.get(location, "po_1")).thenReturn(payout("po_1", "5.00", PayoutStatus.PAID, false));

    PayoutDetail detail = payouts.detail(location, "po_1");

    assertThat(detail.summary().parts()).isEmpty();
    assertThat(detail.lines()).isEmpty();
    verify(stripe, never()).entries(any(), any(), anyInt());
  }

  @Test
  void detail_withoutEntriesYet_givesNoPartsRatherThanZeros() {
    when(stripe.get(location, "po_1"))
        .thenReturn(payout("po_1", "9.00", PayoutStatus.PENDING, true));
    when(stripe.entries(location, "po_1", Payouts.MAX_ENTRIES))
        .thenReturn(new Entries(List.of(), false));

    assertThat(payouts.detail(location, "po_1").summary().parts()).isEmpty();
  }

  @Test
  void detail_withMoreEntriesThanAreRead_givesNoPartsRatherThanWrongOnes() {
    when(stripe.get(location, "po_1")).thenReturn(payout("po_1", "9.00", PayoutStatus.PAID, true));
    when(stripe.entries(location, "po_1", Payouts.MAX_ENTRIES))
        .thenReturn(new Entries(List.of(entry(Kind.FEE, null, "-1.00", "0.00")), true));

    PayoutDetail detail = payouts.detail(location, "po_1");

    assertThat(detail.summary().parts()).isEmpty();
    assertThat(detail.lines()).extracting(PayoutLine::orderId).containsExactly(Optional.empty());
  }

  @Test
  void list_givesEachPayoutItsParts() {
    when(stripe.list(location, Optional.of("po_9"), 10))
        .thenReturn(
            new PayoutPage(List.of(payout("po_1", "8.00", PayoutStatus.IN_TRANSIT, true)), true));
    when(stripe.entries(location, "po_1", Payouts.MAX_LISTED_ENTRIES))
        .thenReturn(new Entries(List.of(entry(Kind.SALE, "ch_1", "9.00", "1.00")), false));

    Payouts.PayoutList list = payouts.list(location, Optional.of("po_9"), 10);

    assertThat(list.hasMore()).isTrue();
    assertThat(list.payouts())
        .singleElement()
        .satisfies(
            row -> assertThat(row.parts()).map(PayoutParts::sales).contains(Money.of("9", "USD")));
  }

  @Test
  void list_leavesThePartsOfVeryLargePayout_toThePayoutItself() {
    when(stripe.list(location, Optional.empty(), 10))
        .thenReturn(
            new PayoutPage(List.of(payout("po_1", "8.00", PayoutStatus.PAID, true)), false));
    when(stripe.entries(location, "po_1", Payouts.MAX_LISTED_ENTRIES))
        .thenReturn(new Entries(List.of(entry(Kind.SALE, "ch_1", "9.00", "1.00")), true));

    assertThat(payouts.list(location, Optional.empty(), 10).payouts())
        .extracting(PayoutSummary::parts)
        .containsExactly(Optional.empty());
  }

  @Test
  void overview_isTheSoonestPayoutOnItsWay_andTheMonthWhereTheLocationIs() {
    LocalDate february = LocalDate.parse("2027-02-01");
    when(stripe.arrivingFrom(location, february.minusDays(Payouts.LATE_DAYS)))
        .thenReturn(
            List.of(
                arriving("po_4", "4.00", PayoutStatus.PENDING, "2027-03-03"),
                arriving("po_3", "3.00", PayoutStatus.IN_TRANSIT, "2027-03-02"),
                arriving("po_2", "2.00", PayoutStatus.PAID, "2027-02-26"),
                arriving("po_1", "1.50", PayoutStatus.PAID, "2027-02-25"),
                arriving("po_0", "7.00", PayoutStatus.FAILED, "2027-02-24"),
                arriving("po_late", "6.00", PayoutStatus.IN_TRANSIT, "2027-01-29"),
                arriving("po_march", "8.00", PayoutStatus.PAID, "2027-03-01"),
                arriving("po_january", "9.00", PayoutStatus.PAID, "2027-01-28")));
    when(stripe.balance(location))
        .thenReturn(new AccountBalance(List.of(usd("12.00")), List.of(usd("0.00"))));
    when(payments.sumCardSales(
            location, "USD", PaymentStatus.SUCCEEDED, Instant.parse("2027-02-01T05:00:00Z")))
        .thenReturn(new CardSales(new BigDecimal("100.00"), new BigDecimal("3.20")));

    Overview overview = payouts.overview(location);

    assertThat(overview.nextPayout()).map(Payout::id).contains("po_late");
    assertThat(overview.processing()).containsExactly(usd("12.00"));
    assertThat(overview.month())
        .isEqualTo(new Payouts.MonthTotals(february, 2, usd("3.50"), usd("100.00"), usd("3.20")));
  }

  @Test
  void anUnknownLocation_isNotFound_beforeStripeIsAsked() {
    UUID unknown = UUID.randomUUID();
    when(locations.find(unknown)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> payouts.overview(unknown))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(PlatformErrorCode.NOT_FOUND));
    verify(stripe, never()).arrivingFrom(any(), any());
  }

  private static Payout payout(String id, String amount, PayoutStatus status, boolean automatic) {
    return new Payout(
        id,
        usd(amount),
        LocalDate.parse("2027-02-26"),
        status,
        Optional.empty(),
        Optional.empty(),
        automatic);
  }

  private static Payout arriving(String id, String amount, PayoutStatus status, String day) {
    return new Payout(
        id, usd(amount), LocalDate.parse(day), status, Optional.empty(), Optional.empty(), true);
  }

  private static PayoutEntry entry(Kind kind, String source, String amount, String fee) {
    return new PayoutEntry(
        "txn_%s".formatted(source), kind, Optional.ofNullable(source), usd(amount), usd(fee), AT);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
