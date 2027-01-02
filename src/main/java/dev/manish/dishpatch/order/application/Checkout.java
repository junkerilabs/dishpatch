package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.OffersAgreed;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.order.application.CheckoutPricing.PricedAsSold;
import dev.manish.dishpatch.order.application.CheckoutPricing.PricedCheckout;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.AddedServiceCharge;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.TakenOffline;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns a cart into an order exactly once (KAN-193). In one transaction it checks the cart and
 * prices it as a quote does ({@link CheckoutPricing}), takes the next order number, writes the
 * order with its price snapshots and first status, reserves the coupon within its database-enforced
 * limits, spends the customer's loyalty points or reward (taken off before tax, like the coupon),
 * publishes {@code OrderPlaced}, whose listeners schedule the confirmation email, printing and the
 * rest in the same transaction, and accepts a cash order at a location that accepts orders
 * automatically (KAN-306). Any failure rolls all of it back. A retry with the same {@code
 * Idempotency-Key} gets the first order back instead of a second one.
 */
@Service
public class Checkout {

  private final CheckoutPricing pricing;
  private final CouponUsage couponUsage;
  private final LoyaltyOrders loyalty;
  private final CateringDays cateringDays;
  private final OrderNumbers numbers;
  private final OrderPlacement placement;
  private final OrderStatuses statuses;
  private final OrderRepository orders;
  private final OrderQueries queries;
  private final NewLines newLines;
  private final IdempotentRequests idempotentRequests;
  private final CustomItemAudit customItems;
  private final OfflineOrders offlineOrders;
  private final TableService tables;
  private final TableSittings sittings;
  private final CheckoutProperties limits;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param pricing checks the cart and prices the order, as a quote does
   * @param couponUsage reserves the coupon's use
   * @param loyalty spends the customer's points or reward and records what the order will earn
   * @param cateringDays keeps a location to its number of catering orders a day
   * @param numbers hands out order numbers
   * @param placement writes the order and publishes it
   * @param statuses accepts an order that needs no online payment, when its location does so itself
   * @param orders reads the placed order
   * @param queries reads the order back
   * @param newLines snapshots what was ordered
   * @param idempotentRequests runs each request once per key
   * @param customItems records what staff named and priced themselves
   * @param offlineOrders takes in what a till sold without a connection
   * @param tables knows the tables and courses that staff name
   * @param sittings knows since when the guests of a table are there
   * @param limits which unpaid orders staff look at first
   * @param events tells who wants the restaurant's offers
   * @param clock the placement time
   */
  Checkout(
      CheckoutPricing pricing,
      CouponUsage couponUsage,
      LoyaltyOrders loyalty,
      CateringDays cateringDays,
      OrderNumbers numbers,
      OrderPlacement placement,
      OrderStatuses statuses,
      OrderRepository orders,
      OrderQueries queries,
      NewLines newLines,
      IdempotentRequests idempotentRequests,
      CustomItemAudit customItems,
      OfflineOrders offlineOrders,
      TableService tables,
      TableSittings sittings,
      CheckoutProperties limits,
      ApplicationEventPublisher events,
      Clock clock) {
    this.pricing = pricing;
    this.couponUsage = couponUsage;
    this.loyalty = loyalty;
    this.cateringDays = cateringDays;
    this.numbers = numbers;
    this.placement = placement;
    this.statuses = statuses;
    this.orders = orders;
    this.queries = queries;
    this.newLines = newLines;
    this.idempotentRequests = idempotentRequests;
    this.customItems = customItems;
    this.offlineOrders = offlineOrders;
    this.tables = tables;
    this.sittings = sittings;
    this.limits = limits;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Places an order, or returns the one placed by an earlier request with the same key.
   *
   * @param request what the customer ordered
   * @param customer the signed-in customer or the guest
   * @param source the website or the restaurant's app
   * @param idempotencyKey the client's key for this request
   * @return the order, and whether it was placed by an earlier request
   * @throws DomainException with the cart's, coupon's, pricing's or this module's codes for a cart
   *     that cannot be ordered, or the idempotency codes for a reused or unfinished key
   */
  @Transactional
  public Placed place(
      PlaceOrder request, OrderCustomer customer, OrderSource source, String idempotencyKey) {
    IdempotentRequest idempotent =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_ORDER, caller(customer), idempotencyKey, request);
    IdempotentResponse<PlacedOrder> response =
        idempotentRequests.run(
            idempotent,
            HttpStatus.CREATED,
            PlacedOrder.class,
            () -> write(request, customer, source));
    return placed(response);
  }

  /**
   * Places an order that staff take for a walk-in or a caller (KAN-367), or returns the one placed
   * by an earlier request with the same key. It starts accepted, in the staff member's name, and
   * stays unpaid until the guest pays at the restaurant. One that the till sold while it had no
   * connection (KAN-382) is written once, whatever the key and whoever sends it.
   *
   * @param order what the guest ordered, and who it is for
   * @param staffId the staff member
   * @param device the paired till they are on, or empty in a browser
   * @param idempotencyKey the client's key for this request
   * @return the order, and whether it was placed by an earlier request
   * @throws DomainException with the cart's or pricing's codes for a cart that cannot be ordered,
   *     or the idempotency codes for a reused or unfinished key
   */
  @Transactional
  public Placed placeByStaff(
      StaffOrder order, UUID staffId, Optional<UUID> device, String idempotencyKey) {
    IdempotentRequest idempotent =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_ORDER, "staff:%s".formatted(staffId), idempotencyKey, order);
    IdempotentResponse<PlacedOrder> response =
        idempotentRequests.run(
            idempotent,
            HttpStatus.CREATED,
            PlacedOrder.class,
            () ->
                new PlacedOrder(
                    order
                        .offline()
                        .flatMap(
                            sold -> offlineOrders.arrived(order.order().cart().locationId(), sold))
                        .orElseGet(() -> writeByStaff(order, staffId, device))));
    return new Placed(queries.staffDetailOf(order(response)), response.replayed());
  }

  private UUID writeByStaff(StaffOrder order, UUID staffId, Optional<UUID> device) {
    OrderSource source = OrderSource.till(staffId, device);
    UUID id =
        order
            .offline()
            .map(sold -> writeSoldOffline(order, sold, staffId, source))
            .orElseGet(() ->
                write(
                    order.order(),
                    order.guest(),
                    pricing.priceAtTill(order.order(), pricing.serviceCharge(order)),
                    source,
                    order.label(),
                    clock.instant(),
                    Optional.empty(),
                    order.table(),
                    pricing.serviceCharge(order)));
    statuses.acceptTakenBy(staffId, id);
    customItems.sold(id, staffId, order.order().cart().lines());
    return id;
  }

  private UUID writeSoldOffline(
      StaffOrder order, SoldOffline sold, UUID staffId, OrderSource source) {
    Instant now = clock.instant();
    Instant placedAt = OfflineOrders.placedAt(sold, now);
    AddedServiceCharge serviceCharge = pricing.serviceCharge(order);
    PricedAsSold priced = pricing.priceAsSold(order.order(), sold.unitPrices(), serviceCharge);
    TakenOffline taken = OfflineOrders.taken(sold, priced, now);
    UUID id =
        OfflineOrders.once(() ->
            write(
                order.order(),
                order.guest(),
                priced.sold(),
                source,
                order.label(),
                placedAt,
                Optional.of(taken),
                order.table(),
                serviceCharge));
    offlineOrders.audit(id, staffId, taken);
    return id;
  }

  private Placed placed(IdempotentResponse<PlacedOrder> response) {
    return new Placed(queries.detailOf(order(response)), response.replayed());
  }

  private Order order(IdempotentResponse<PlacedOrder> response) {
    return orders.findById(response.body().orderId()).orElseThrow(OrderQueries::notFound);
  }

  private PlacedOrder write(PlaceOrder request, OrderCustomer customer, OrderSource source) {
    PricedCheckout priced = pricing.price(request, customerId(customer), source.channel());
    Money charge = priced.fees().breakdown().charge();
    requireExpected(request.expectedTotal(), charge);
    // Only customers and guests check out here, so nothing in the request can say otherwise, and
    // only staff give an order a label.
    UUID id =
        write(
            request,
            customer,
            priced,
            source,
            Optional.empty(),
            clock.instant(),
            Optional.empty(),
            TableAsk.none(request.cart().lines().size()),
            AddedServiceCharge.NONE);
    if (request.paymentMethod() == PaymentMethod.ONLINE && charge.amount().signum() == 0) {
      // A coupon or reward covered everything, and a card cannot be charged nothing, so no payment
      // will ever arrive to release the order to the kitchen (KAN-279).
      statuses.recordPaymentReceived(id);
    }
    // A cash order is accepted here, so the customer reads its final version; a card order waits
    // for its payment (AutoAcceptance), and a large one that nobody paid for waits for staff.
    if (!needsStaff(request, charge)) {
      statuses.acceptAutomatically(id);
    }
    if (request.offersByEmail()) {
      events.publishEvent(new OffersAgreed(id));
    }
    return new PlacedOrder(id);
  }

  private UUID write(
      PlaceOrder request,
      OrderCustomer customer,
      PricedCheckout priced,
      OrderSource source,
      Optional<String> label,
      Instant placedAt,
      Optional<TakenOffline> takenOffline,
      TableAsk table,
      AddedServiceCharge serviceCharge) {
    Cart cart = request.cart();
    UUID locationId = cart.locationId();
    final Optional<UUID> customerId = customerId(customer);
    Charges charges = priced.charges();
    OrderFees orderFees = priced.fees();
    Optional<CouponQuote> coupon = priced.coupon();
    Optional<LocalDate> cateringDate = Optional.ofNullable(priced.cart().cateringDate());
    cateringDate.ifPresent(date -> cateringDays.requirePlace(locationId, date));
    String orderNumber =
        numbers.next(
            locationId,
            priced.timeZone(),
            // Locations have no daily reset setting yet, so numbers simply count up.
            new OrderNumberFormat(charges.orderPrefix(), false),
            placedAt);
    Order order =
        placement.place(
            new NewOrder(
                locationId,
                orderNumber,
                customer,
                cart.fulfillment(),
                priced.deliveryAddress(),
                request.paymentMethod(),
                charges.taxRate(),
                priced.order().breakdown(),
                orderFees.breakdown(),
                orderFees.planId(),
                NewLines.served(
                    newLines.of(locationId, priced.cart().lines(), priced.order().lines()),
                    tables.lines(locationId, table.lines())),
                coupon.map(quote -> new NewOrder.AppliedCoupon(quote.couponId(), quote.code())),
                request.specialInstructions(),
                charges.autoAcceptsOrders(),
                placedAt,
                Optional.ofNullable(cart.requestedTime())
                    .map(time ->
                        new NewOrder.Schedule(time, priced.cart().kitchenAt(), cateringDate)),
                source,
                label,
                takenOffline,
                tables.seating(locationId, table, Seating.NONE, cart.fulfillment()),
                serviceCharge,
                priced.automatic()));
    sittings.ordered(order);
    // The rate the quote disclosed now is the rate a credit card pays (KAN-238).
    priced.creditCardSurchargeRate().ifPresent(order::offerCreditCardSurcharge);
    coupon.ifPresent(quote -> couponUsage.reserve(quote, order.getId(), customerId));
    LoyaltyOrders.Placed spent =
        loyalty.place(
            new LoyaltyOrders.OrderLoyalty(
                order.getId(),
                customerId.orElse(null),
                locationId,
                priced.timeZone(),
                priced.loyaltyRequest().lines(),
                priced.loyaltyRequest().subtotalAfterCoupon(),
                request.rewardId(),
                request.redeemPoints()));
    if (!spent.discount().equals(priced.loyaltyDiscount())) {
      // The balance or the reward changed between the quote and the member's lock; the order was
      // priced with the old discount, so it is rolled back and the customer checks out again.
      throw new DomainException(
          OrderErrorCode.LOYALTY_DISCOUNT_CHANGED,
          "Your rewards changed while you checked out. Check your order and try again.");
    }
    return order.getId();
  }

  /** Whether the kitchen would cook more than usual for an order that is not paid yet. */
  private boolean needsStaff(PlaceOrder request, Money charge) {
    return request.paymentMethod() != PaymentMethod.ONLINE
        && (charge.amount().compareTo(limits.unpaidAutoAcceptMaxTotal()) > 0
            || request.cart().units() > limits.unpaidAutoAcceptMaxUnits());
  }

  /** Refuses an order that costs something else than the customer agreed to, when they said. */
  private static void requireExpected(@Nullable BigDecimal expected, Money charge) {
    if (expected != null && expected.compareTo(charge.amount()) != 0) {
      DomainException refusal =
          new DomainException(
              OrderErrorCode.ORDER_TOTAL_CHANGED,
              "The order now comes to %s %s. Check it and order again."
                  .formatted(charge.amount().toPlainString(), charge.currency().getCurrencyCode()));
      refusal.getBody().setProperty("total", charge);
      throw refusal;
    }
  }

  private static Optional<UUID> customerId(OrderCustomer customer) {
    return customer instanceof OrderCustomer.SignedIn signedIn
        ? Optional.of(signedIn.userId())
        : Optional.empty();
  }

  /** Whose key it is: the customer's account, or the guest's email. */
  private static String caller(OrderCustomer customer) {
    return switch (customer) {
      case OrderCustomer.SignedIn signedIn -> signedIn.userId().toString();
      case OrderCustomer.Guest guest -> "guest:%s".formatted(guest.email());
      case OrderCustomer.WalkIn walkIn ->
          throw new IllegalArgumentException("Staff place a walk-in's order");
    };
  }

  /**
   * What the customer ordered.
   *
   * @param cart the cart, with where to deliver
   * @param paymentMethod how the customer pays
   * @param tip the tip; zero for none
   * @param couponCode the store coupon's code, when the customer entered one
   * @param specialInstructions a note for the whole order, saved as typed; empty for none
   * @param deliveryInstructions a note for the driver, or null
   * @param rewardId the loyalty reward the customer chose, or null
   * @param redeemPoints the loyalty points the customer chose to pay with; 0 for none
   * @param guestEmail the guest's address, which a code for one guest goes by; empty for a customer
   *     with an account and while a guest hasn't typed it
   * @param offersByEmail whether they ticked that they want the restaurant's offers (KAN-514)
   * @param expectedTotal the total the customer was shown, or null to take the order at any
   */
  public record PlaceOrder(
      Cart cart,
      PaymentMethod paymentMethod,
      BigDecimal tip,
      Optional<String> couponCode,
      String specialInstructions,
      String deliveryInstructions,
      UUID rewardId,
      int redeemPoints,
      Optional<String> guestEmail,
      boolean offersByEmail,
      @Nullable BigDecimal expectedTotal) {

    /**
     * Requires the cart and payment method, and reads a left-out tip, coupon or note as none.
     *
     * @throws IllegalArgumentException if the points are negative
     */
    public PlaceOrder {
      Objects.requireNonNull(cart, "cart");
      Objects.requireNonNull(paymentMethod, "paymentMethod");
      tip = Objects.requireNonNullElse(tip, BigDecimal.ZERO);
      couponCode = Objects.requireNonNullElse(couponCode, Optional.empty());
      specialInstructions = Objects.requireNonNullElse(specialInstructions, "");
      guestEmail = Objects.requireNonNullElse(guestEmail, Optional.empty());
      if (redeemPoints < 0) {
        throw new IllegalArgumentException("The points to pay with cannot be negative");
      }
    }

    /**
     * An order at whatever it comes to.
     *
     * @param cart as above
     * @param paymentMethod as above
     * @param tip as above
     * @param couponCode as above
     * @param specialInstructions as above
     * @param deliveryInstructions as above
     * @param rewardId as above
     * @param redeemPoints as above
     */
    public PlaceOrder(
        Cart cart,
        PaymentMethod paymentMethod,
        BigDecimal tip,
        Optional<String> couponCode,
        String specialInstructions,
        String deliveryInstructions,
        UUID rewardId,
        int redeemPoints) {
      this(
          cart,
          paymentMethod,
          tip,
          couponCode,
          specialInstructions,
          deliveryInstructions,
          rewardId,
          redeemPoints,
          Optional.empty(),
          false,
          null);
    }
  }

  /**
   * An order that staff take.
   *
   * @param order what the guest ordered
   * @param guest what they said about themselves
   * @param label what staff call the order by, such as a table number; empty for none
   * @param offline how the till sold it when it had no connection; empty for an order taken now
   * @param table where the guests sit and how each line is served
   */
  public record StaffOrder(
      PlaceOrder order,
      OrderCustomer.WalkIn guest,
      Optional<String> label,
      Optional<SoldOffline> offline,
      TableAsk table) {}

  /**
   * What the till says about an order it took without a connection.
   *
   * @param id the till's own id of the order
   * @param number the number it told the guest
   * @param takenAt when it took the order, by the server's clock as far as the till knew it
   * @param total what it showed the guest
   * @param unitPrices what one of each line was sold for, its choices included; empty for the
   *     menu's price
   */
  public record SoldOffline(
      UUID id,
      String number,
      Instant takenAt,
      BigDecimal total,
      List<Optional<BigDecimal>> unitPrices) {

    /** Checks the parts are present and copies the prices. */
    public SoldOffline {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(number, "number");
      Objects.requireNonNull(takenAt, "takenAt");
      Objects.requireNonNull(total, "total");
      unitPrices = List.copyOf(unitPrices);
    }
  }

  /**
   * What a request with a key is answered with again, saved as JSON with the key.
   *
   * @param orderId the order
   */
  public record PlacedOrder(UUID orderId) {}

  /**
   * The order as placed.
   *
   * @param detail the order, read back with its history
   * @param replayed whether an earlier request with the same key placed it
   */
  public record Placed(Detail detail, boolean replayed) {}
}
