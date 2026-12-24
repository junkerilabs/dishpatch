package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Detail;
import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.NewOrderLine;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderNumberFormat;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.PricedLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingRequest;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns a cart into an order exactly once (KAN-193). In one transaction it checks the cart, prices
 * it with the shared calculator, takes the next order number, writes the order with its price
 * snapshots and first status, reserves the coupon within its database-enforced limits, spends the
 * customer's loyalty points or reward (taken off before tax, like the coupon), publishes {@code
 * OrderPlaced}, whose listeners schedule the confirmation email, printing and the rest in the same
 * transaction, and accepts a cash order at a location that accepts orders automatically (KAN-306).
 * Any failure rolls all of it back. A retry with the same {@code Idempotency-Key} gets the first
 * order back instead of a second one.
 */
@Service
public class Checkout {

  private final CartChecks carts;
  private final LocationOrdering locations;
  private final LocationProfiles profiles;
  private final LocationOrderFees fees;
  private final CouponChecks coupons;
  private final CouponUsage couponUsage;
  private final OrderPricing pricing;
  private final LoyaltyQuotes loyaltyQuotes;
  private final LoyaltyOrders loyalty;
  private final CateringDays cateringDays;
  private final OrderNumbers numbers;
  private final OrderPlacement placement;
  private final OrderStatuses statuses;
  private final OrderRepository orders;
  private final OrderQueries queries;
  private final IdempotentRequests idempotentRequests;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param carts checks the cart
   * @param locations the location's charges and accepted payment methods
   * @param profiles the location's time zone, for the order number's day
   * @param fees the order's online fees, kept as its snapshot
   * @param coupons works out a coupon's discount
   * @param couponUsage reserves the coupon's use
   * @param pricing prices the order
   * @param loyaltyQuotes works out what the customer's loyalty choice takes off
   * @param loyalty spends the customer's points or reward and records what the order will earn
   * @param cateringDays keeps a location to its number of catering orders a day
   * @param numbers hands out order numbers
   * @param placement writes the order and publishes it
   * @param statuses accepts an order that needs no online payment, when its location does so itself
   * @param orders tells whether a customer ordered before
   * @param queries reads the order back
   * @param idempotentRequests runs each request once per key
   * @param clock the placement time
   */
  Checkout(
      CartChecks carts,
      LocationOrdering locations,
      LocationProfiles profiles,
      LocationOrderFees fees,
      CouponChecks coupons,
      CouponUsage couponUsage,
      OrderPricing pricing,
      LoyaltyQuotes loyaltyQuotes,
      LoyaltyOrders loyalty,
      CateringDays cateringDays,
      OrderNumbers numbers,
      OrderPlacement placement,
      OrderStatuses statuses,
      OrderRepository orders,
      OrderQueries queries,
      IdempotentRequests idempotentRequests,
      Clock clock) {
    this.carts = carts;
    this.locations = locations;
    this.profiles = profiles;
    this.fees = fees;
    this.coupons = coupons;
    this.couponUsage = couponUsage;
    this.pricing = pricing;
    this.loyaltyQuotes = loyaltyQuotes;
    this.loyalty = loyalty;
    this.cateringDays = cateringDays;
    this.numbers = numbers;
    this.placement = placement;
    this.statuses = statuses;
    this.orders = orders;
    this.queries = queries;
    this.idempotentRequests = idempotentRequests;
    this.clock = clock;
  }

  /**
   * Places an order, or returns the one placed by an earlier request with the same key.
   *
   * @param request what the customer ordered
   * @param customer the signed-in customer or the guest
   * @param idempotencyKey the client's key for this request
   * @return the order, and whether it was placed by an earlier request
   * @throws DomainException with the cart's, coupon's, pricing's or this module's codes for a cart
   *     that cannot be ordered, or the idempotency codes for a reused or unfinished key
   */
  @Transactional
  public Placed place(PlaceOrder request, OrderCustomer customer, String idempotencyKey) {
    IdempotentRequest idempotent =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_ORDER, caller(customer), idempotencyKey, request);
    IdempotentResponse<PlacedOrder> response =
        idempotentRequests.run(
            idempotent, HttpStatus.CREATED, PlacedOrder.class, () -> write(request, customer));
    Order order = orders.findById(response.body().orderId()).orElseThrow(OrderQueries::notFound);
    return new Placed(queries.detailOf(order), response.replayed());
  }

  private PlacedOrder write(PlaceOrder request, OrderCustomer customer) {
    Cart cart = request.cart();
    UUID locationId = cart.locationId();
    CheckedCart checked = carts.check(cart);
    Charges charges = locations.charges(locationId);
    requireAccepted(request.paymentMethod(), cart, charges);
    Optional<DeliveryAddress> address = deliveryAddress(request, cart.fulfillment());
    var currency = checked.subtotal().currency();
    Money tip = pricing.tip(request.tip(), currency);
    Optional<UUID> customerId = customerId(customer);
    boolean firstOrder = customerId.map(id -> !orders.existsByCustomerId(id)).orElse(false);
    Optional<CouponQuote> coupon =
        request
            .couponCode()
            .map(code ->
                coupons.check(
                    new CouponCheck(
                        code,
                        locationId,
                        customerId,
                        firstOrder,
                        checked.lines().stream().map(Checkout::couponLine).toList())));
    LocationProfiles.LocationProfile profile =
        profiles
            .find(locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
    Money couponDiscount = coupon.map(CouponQuote::discount).orElse(Money.zero(currency));
    List<LoyaltyQuotes.PricedLine> loyaltyLines =
        checked.lines().stream().map(Checkout::loyaltyLine).toList();
    Money subtotalAfterCoupon = checked.subtotal().minus(couponDiscount);
    Money loyaltyDiscount =
        loyaltyDiscount(
            request,
            customerId,
            locationId,
            profile,
            loyaltyLines,
            subtotalAfterCoupon,
            firstOrder);
    PricedOrder priced =
        pricing.price(
            new PricingRequest(
                checked.priceLines(),
                cart.fulfillment(),
                new LocationCharges(
                    charges.taxRate(),
                    charges.restaurantFee(),
                    cart.fulfillment() == Fulfillment.DELIVERY,
                    checked.deliveryFee()),
                // Loyalty's discount comes off before tax, like the coupon's (ADR 0018).
                couponDiscount.plus(loyaltyDiscount),
                tip));
    PriceBreakdown breakdown = priced.breakdown();
    OrderFees orderFees =
        fees.fees(
            locationId,
            breakdown.subtotal().minus(breakdown.discount()),
            breakdown.total(),
            request.paymentMethod() == PaymentMethod.ONLINE);
    Optional<LocalDate> cateringDate = Optional.ofNullable(checked.cateringDate());
    cateringDate.ifPresent(date -> cateringDays.requirePlace(locationId, date));
    Instant now = clock.instant();
    String orderNumber =
        numbers.next(
            locationId,
            profile.timeZone(),
            // Locations have no daily reset setting yet, so numbers simply count up.
            new OrderNumberFormat(charges.orderPrefix(), false),
            now);
    Order order =
        placement.place(
            new NewOrder(
                locationId,
                orderNumber,
                customer,
                cart.fulfillment(),
                address,
                request.paymentMethod(),
                charges.taxRate(),
                breakdown,
                orderFees.breakdown(),
                orderFees.planId(),
                lines(checked, priced),
                coupon.map(quote -> new NewOrder.AppliedCoupon(quote.couponId(), quote.code())),
                request.specialInstructions(),
                charges.autoAcceptsOrders(),
                now,
                Optional.ofNullable(cart.requestedTime())
                    .map(time -> new NewOrder.Schedule(time, checked.kitchenAt(), cateringDate))));
    if (request.paymentMethod() == PaymentMethod.ONLINE) {
      // The rate the quote disclosed now is the rate a credit card pays (KAN-238).
      fees.creditCardSurchargeRate(locationId).ifPresent(order::offerCreditCardSurcharge);
    }
    coupon.ifPresent(quote ->
        couponUsage.reserve(quote.couponId(), order.getId(), customerId, quote.discount()));
    LoyaltyOrders.Placed spent =
        loyalty.place(
            new LoyaltyOrders.OrderLoyalty(
                order.getId(),
                customerId.orElse(null),
                locationId,
                profile.timeZone(),
                loyaltyLines,
                subtotalAfterCoupon,
                request.rewardId(),
                request.redeemPoints()));
    if (!spent.discount().equals(loyaltyDiscount)) {
      // The balance or the reward changed between the quote and the member's lock; the order was
      // priced with the old discount, so it is rolled back and the customer checks out again.
      throw new DomainException(
          OrderErrorCode.LOYALTY_DISCOUNT_CHANGED,
          "Your rewards changed while you checked out. Check your order and try again.");
    }
    // A cash order is accepted here, so the customer reads its final version; a card order waits
    // for its payment (AutoAcceptance).
    statuses.acceptAutomatically(order.getId());
    return new PlacedOrder(order.getId());
  }

  /**
   * What the customer's loyalty reward or points take off, from a quote that changes nothing. No
   * choice takes nothing off. A choice that cannot be used takes nothing off here, and placement
   * then refuses it with loyalty's own error.
   */
  private Money loyaltyDiscount(
      PlaceOrder request,
      Optional<UUID> customerId,
      UUID locationId,
      LocationProfiles.LocationProfile profile,
      List<LoyaltyQuotes.PricedLine> lines,
      Money subtotalAfterCoupon,
      boolean firstOrder) {
    Money none = Money.zero(subtotalAfterCoupon.currency());
    if (request.rewardId() == null && request.redeemPoints() == 0) {
      return none;
    }
    LoyaltyQuotes.Selection selection =
        loyaltyQuotes
            .quote(
                new LoyaltyQuotes.QuoteRequest(
                    customerId.orElse(null),
                    locationId,
                    profile.timeZone(),
                    lines,
                    subtotalAfterCoupon,
                    request.rewardId(),
                    request.redeemPoints(),
                    firstOrder))
            .selection();
    return selection == null || selection.error() != null ? none : selection.discount();
  }

  /**
   * Refuses a method the location does not take or that does not fit how the order is fulfilled. A
   * catering order is paid in full when it is placed (KAN-304), so it takes no cash.
   */
  private static void requireAccepted(PaymentMethod method, Cart cart, Charges charges) {
    if (cart.catering() && method != PaymentMethod.ONLINE) {
      throw new DomainException(
          OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED,
          "A catering order is paid online when it is placed");
    }
    Fulfillment fulfillment = cart.fulfillment();
    boolean accepted =
        switch (method) {
          case ONLINE -> charges.acceptsOnline();
          case CASH_ON_PICKUP -> fulfillment == Fulfillment.PICKUP && charges.acceptsCashOnPickup();
          case CASH_ON_DELIVERY ->
              fulfillment == Fulfillment.DELIVERY && charges.acceptsCashOnDelivery();
        };
    if (!accepted) {
      throw new DomainException(
          OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED,
          "This location does not take %s for %s orders"
              .formatted(
                  method.name().toLowerCase(Locale.ROOT).replace('_', ' '),
                  fulfillment.name().toLowerCase(Locale.ROOT)));
    }
  }

  private static Optional<DeliveryAddress> deliveryAddress(
      PlaceOrder request, Fulfillment fulfillment) {
    if (fulfillment == Fulfillment.PICKUP) {
      return Optional.empty();
    }
    Cart.Delivery place = request.cart().delivery();
    if (place == null || place.address() == null) {
      throw new DomainException(
          OrderErrorCode.DELIVERY_ADDRESS_MISSING, "Give the street address to deliver to");
    }
    var given = place.address();
    return Optional.of(
        new DeliveryAddress(
            given.line1(),
            given.line2().isEmpty() ? null : given.line2(),
            given.city(),
            given.region(),
            given.postalCode(),
            given.countryCode(),
            request.deliveryInstructions()));
  }

  private static List<NewOrderLine> lines(CheckedCart checked, PricedOrder priced) {
    List<NewOrderLine> lines = new ArrayList<>();
    for (int i = 0; i < checked.lines().size(); i++) {
      CheckedCart.Line line = checked.lines().get(i);
      PricedLine pricedLine = priced.lines().get(i);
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
              pricedLine));
    }
    return lines;
  }

  private static LoyaltyQuotes.PricedLine loyaltyLine(CheckedCart.Line line) {
    return new LoyaltyQuotes.PricedLine(
        line.itemId(), line.quantity(), line.itemPrice(), line.priceLine().lineTotal());
  }

  private static CouponLine couponLine(CheckedCart.Line line) {
    return new CouponLine(
        line.itemId(), line.categoryId(), line.itemPrice(), line.priceLine().lineTotal());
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
   */
  public record PlaceOrder(
      Cart cart,
      PaymentMethod paymentMethod,
      BigDecimal tip,
      Optional<String> couponCode,
      String specialInstructions,
      String deliveryInstructions,
      UUID rewardId,
      int redeemPoints) {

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
      if (redeemPoints < 0) {
        throw new IllegalArgumentException("The points to pay with cannot be negative");
      }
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
