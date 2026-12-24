package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Payout;
import dev.manish.dishpatch.payment.domain.PayoutEntry;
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
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;

/**
 * What Stripe sent to a location's bank, what is on its way and the orders inside each payout
 * (KAN-319). Stripe holds the record, so every answer is read from it and nothing is stored; it is
 * called outside any database transaction.
 */
@Service
public class Payouts {

  /** The most movements read for one payout, about a week of a very busy location. */
  static final int MAX_ENTRIES = 1000;

  /**
   * The most movements read for each payout in a list, three calls to Stripe. A payout that holds
   * more shows its parts when it is opened.
   */
  static final int MAX_LISTED_ENTRIES = 300;

  /** How far back a payout that is late may have been due and still count as on its way. */
  static final int LATE_DAYS = 30;

  private final LocationProfiles locations;
  private final StripePayouts stripe;
  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final DisputeRepository disputes;
  private final OrderReferences orders;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param locations checks the location is the tenant's
   * @param stripe reads payouts and the balance
   * @param payments finds the order of a charge
   * @param refunds finds the order of a refund
   * @param disputes finds the order of a dispute
   * @param orders the numbers people know orders by
   * @param clock decides which month it is
   */
  Payouts(
      LocationProfiles locations,
      StripePayouts stripe,
      PaymentRepository payments,
      RefundRepository refunds,
      DisputeRepository disputes,
      OrderReferences orders,
      Clock clock) {
    this.locations = locations;
    this.stripe = stripe;
    this.payments = payments;
    this.refunds = refunds;
    this.disputes = disputes;
    this.orders = orders;
    this.clock = clock;
  }

  /**
   * A page of a location's payouts, newest first, each with what adds up to it. Stripe is asked
   * once for the page and at least once for each payout on it, so pages are short.
   *
   * @param locationId the location
   * @param after the last payout of the previous page, or empty for the first page
   * @param size the most to return
   * @return the page
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or as
   *     {@link StripePayouts#list} does
   */
  public PayoutList list(UUID locationId, Optional<String> after, int size) {
    location(locationId);
    PayoutPage page = stripe.list(locationId, after, size);
    return new PayoutList(
        page.payouts().stream()
            .map(payout ->
                new PayoutSummary(
                    payout, parts(payout, entries(locationId, payout, MAX_LISTED_ENTRIES))))
            .toList(),
        page.hasMore());
  }

  /**
   * The next payout to arrive, what is still processing and this month's totals.
   *
   * @param locationId the location
   * @return the overview
   * @throws DomainException as {@link #list} does
   */
  public Overview overview(UUID locationId) {
    LocationProfile location = location(locationId);
    LocalDate today = LocalDate.now(clock.withZone(location.timeZone()));
    LocalDate firstDay = today.withDayOfMonth(1);
    // One read serves both: a late payout can still be on its way after the month it was due in.
    List<Payout> payouts = stripe.arrivingFrom(locationId, firstDay.minusDays(LATE_DAYS));
    Optional<Payout> next =
        payouts.stream()
            .filter(payout -> payout.status().isUpcoming())
            .min(Comparator.comparing(Payout::arrivalDate));
    AccountBalance balance = stripe.balance(locationId);
    List<Money> paid =
        payouts.stream()
            .filter(payout -> payout.status() == PayoutStatus.PAID)
            .filter(payout -> YearMonth.from(payout.arrivalDate()).equals(YearMonth.from(firstDay)))
            .map(Payout::amount)
            .filter(amount -> amount.currency().equals(location.currency()))
            .toList();
    CardSales sales =
        payments.sumCardSales(
            locationId,
            location.currency().getCurrencyCode(),
            PaymentStatus.SUCCEEDED,
            firstDay.atStartOfDay(location.timeZone()).toInstant());
    return new Overview(
        next,
        balance.processing(),
        balance.available(),
        new MonthTotals(
            firstDay,
            paid.size(),
            paid.stream().reduce(Money.zero(location.currency()), Money::plus),
            new Money(sales.sales(), location.currency()),
            new Money(sales.fees(), location.currency())));
  }

  /**
   * One payout with the orders inside it.
   *
   * @param locationId the location
   * @param payoutId Stripe's id for the payout
   * @return the payout, its parts and its entries
   * @throws DomainException as {@link #list} does, or with {@link PlatformErrorCode#NOT_FOUND} when
   *     the location has no such payout
   */
  public PayoutDetail detail(UUID locationId, String payoutId) {
    location(locationId);
    Payout payout = stripe.get(locationId, payoutId);
    Entries entries = entries(locationId, payout, MAX_ENTRIES);
    return new PayoutDetail(
        new PayoutSummary(payout, parts(payout, entries)), withOrders(entries.entries()));
  }

  /** Stripe does not record which payments a payout made by hand holds, so that one has none. */
  private Entries entries(UUID locationId, Payout payout, int limit) {
    return payout.automatic()
        ? stripe.entries(locationId, payout.id(), limit)
        : new Entries(List.of(), false);
  }

  private static Optional<PayoutParts> parts(Payout payout, Entries read) {
    return payout.automatic() && !read.hasMore() && !read.entries().isEmpty()
        ? Optional.of(PayoutParts.of(read.entries(), payout.amount()))
        : Optional.empty();
  }

  private List<PayoutLine> withOrders(List<PayoutEntry> entries) {
    List<String> sources =
        entries.stream().map(PayoutEntry::sourceId).flatMap(Optional::stream).distinct().toList();
    if (sources.isEmpty()) {
      return entries.stream()
          .map(entry -> new PayoutLine(entry, Optional.empty(), Optional.empty()))
          .toList();
    }
    Map<String, UUID> orderOf = new HashMap<>();
    Stream.<Function<Collection<String>, List<SourceOrder>>>of(
            payments::findOrdersByChargeIdIn,
            refunds::findOrdersByExternalIdIn,
            disputes::findOrdersByExternalIdIn)
        .flatMap(find -> find.apply(sources).stream())
        .forEach(found -> orderOf.put(found.sourceId(), found.orderId()));
    Map<UUID, String> numbers = orders.numbersOf(List.copyOf(orderOf.values()));
    return entries.stream()
        .map(entry -> {
          Optional<UUID> order = entry.sourceId().map(orderOf::get);
          return new PayoutLine(entry, order, order.map(numbers::get));
        })
        .toList();
  }

  private LocationProfile location(UUID locationId) {
    return locations
        .find(locationId)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such location."));
  }

  /**
   * A page of payouts.
   *
   * @param payouts the payouts, newest first
   * @param hasMore whether older ones follow
   */
  public record PayoutList(List<PayoutSummary> payouts, boolean hasMore) {}

  /**
   * A payout and how its amount came about.
   *
   * @param payout the payout
   * @param parts what adds up to it, or empty when it was made by hand or holds more entries than
   *     are read
   */
  public record PayoutSummary(Payout payout, Optional<PayoutParts> parts) {}

  /**
   * A location's money at Stripe.
   *
   * @param nextPayout the next payout to arrive, or empty when none is on its way
   * @param processing payments Stripe has not settled yet, one amount per currency
   * @param available settled money waiting for a payout, one amount per currency
   * @param month this month so far
   */
  public record Overview(
      Optional<Payout> nextPayout,
      List<Money> processing,
      List<Money> available,
      MonthTotals month) {}

  /**
   * A month so far, in the location's time zone and currency.
   *
   * @param from the first day
   * @param payouts how many payouts reached the bank
   * @param paidOut what they came to
   * @param cardSales what customers paid by card
   * @param processingFees what card processing cost, without Dishpatch's fee
   */
  public record MonthTotals(
      LocalDate from, int payouts, Money paidOut, Money cardSales, Money processingFees) {}

  /**
   * One payout in full.
   *
   * @param summary the payout and its parts
   * @param lines its entries with their orders, newest first
   */
  public record PayoutDetail(PayoutSummary summary, List<PayoutLine> lines) {}

  /**
   * One entry and the order behind it.
   *
   * @param entry the entry
   * @param orderId its order, or empty for a fee, or a payment not taken through Dishpatch
   * @param orderNumber the order's number, when there is an order
   */
  public record PayoutLine(
      PayoutEntry entry, Optional<UUID> orderId, Optional<String> orderNumber) {}

  /**
   * What adds up to a payout. Money taken is negative, so the parts sum to the payout.
   *
   * @param payments how many card payments it holds
   * @param sales the card payments
   * @param refunds money given back to customers
   * @param disputes payments taken back by, or won back from, customers' banks
   * @param fees processing and Dishpatch fees
   * @param other everything else
   */
  public record PayoutParts(
      int payments, Money sales, Money refunds, Money disputes, Money fees, Money other) {

    static PayoutParts of(List<PayoutEntry> entries, Money payout) {
      Map<PayoutEntry.Kind, Money> sums = new HashMap<>();
      Money fees = Money.zero(payout.currency());
      int payments = 0;
      for (PayoutEntry entry : entries) {
        sums.merge(entry.kind(), entry.amount(), Money::plus);
        fees = fees.minus(entry.fee());
        payments += entry.kind() == PayoutEntry.Kind.SALE ? 1 : 0;
      }
      Function<PayoutEntry.Kind, Money> sum =
          kind -> Objects.requireNonNullElse(sums.get(kind), Money.zero(payout.currency()));
      return new PayoutParts(
          payments,
          sum.apply(PayoutEntry.Kind.SALE),
          sum.apply(PayoutEntry.Kind.REFUND),
          sum.apply(PayoutEntry.Kind.DISPUTE),
          fees.plus(sum.apply(PayoutEntry.Kind.FEE)),
          sum.apply(PayoutEntry.Kind.OTHER));
    }
  }
}
