package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationOrderFees;
import dev.manish.dishpatch.location.LocationOrderFees.OrderFees;
import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.location.LocationOrdering.Charges;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.StaffOrder;
import dev.manish.dishpatch.order.domain.AddedServiceCharge;
import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.CardMinimum;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingErrorCode;
import dev.manish.dishpatch.pricing.PricingRequest;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

/**
 * Checks a cart and works out everything the customer would pay for it: the coupon and loyalty
 * discount, tax, fees and tip (KAN-309). {@link Checkout} prices the order it writes here and a
 * quote is answered from here, so the price shown before checkout is the price charged. It reads
 * only: it takes no order number, coupon use or points.
 *
 * <p>Not transactional itself, because checking a delivery address can call the geocoder; placing
 * an order runs it inside the order's transaction.
 */
@Service
@EnableConfigurationProperties(CheckoutProperties.class)
public class CheckoutPricing {

  private final CartChecks carts;
  private final LocationOrdering locations;
  private final LocationProfiles profiles;
  private final LocationOrderFees fees;
  private final CouponChecks coupons;
  private final AutomaticPricing automaticPricing;
  private final OrderPricing pricing;
  private final LoyaltyQuotes loyaltyQuotes;
  private final OrderRepository orders;
  private final ServiceCharges serviceCharges;
  private final CheckoutProperties limits;
  private final CustomerContacts contacts;

  /**
   * Creates the service.
   *
   * @param carts checks the cart
   * @param locations the location's charges and accepted payment methods
   * @param profiles the location's time zone
   * @param fees the order's online fees and credit card surcharge rate
   * @param coupons works out a coupon's discount
   * @param automaticPricing works out what comes off without a code
   * @param pricing the shared calculator
   * @param loyaltyQuotes works out what the customer's loyalty choice takes off
   * @param orders tells whether a customer ordered before
   * @param serviceCharges what a large group is charged for service
   * @param limits the largest tip
   * @param contacts reads an account's address, which a code for one guest goes by
   */
  CheckoutPricing(
      CartChecks carts,
      LocationOrdering locations,
      LocationProfiles profiles,
      LocationOrderFees fees,
      CouponChecks coupons,
      AutomaticPricing automaticPricing,
      OrderPricing pricing,
      LoyaltyQuotes loyaltyQuotes,
      OrderRepository orders,
      ServiceCharges serviceCharges,
      CheckoutProperties limits,
      CustomerContacts contacts) {
    this.carts = carts;
    this.locations = locations;
    this.profiles = profiles;
    this.fees = fees;
    this.coupons = coupons;
    this.automaticPricing = automaticPricing;
    this.pricing = pricing;
    this.loyaltyQuotes = loyaltyQuotes;
    this.orders = orders;
    this.serviceCharges = serviceCharges;
    this.limits = limits;
    this.contacts = contacts;
  }

  /**
   * What an order would cost if it were placed now.
   *
   * @param request the order
   * @param customerId the signed-in customer, or empty for a guest
   * @param channel the website or the restaurant's app
   * @return the price
   * @throws DomainException with the code placing the order would be refused with
   */
  public OrderQuote quote(PlaceOrder request, Optional<UUID> customerId, OrderChannel channel) {
    return quoted(price(request, customerId, channel));
  }

  /**
   * What an order that staff take would cost if it were placed now (KAN-367).
   *
   * @param order the order, with the number of its guests
   * @return the price
   * @throws DomainException with the code placing the order would be refused with
   */
  public OrderQuote quoteAtTill(StaffOrder order) {
    return quoted(priceAtTill(order.order(), serviceCharge(order)));
  }

  private OrderQuote quoted(PricedCheckout priced) {
    priced
        .loyaltyRefusal()
        .ifPresent(why -> {
          throw new DomainException(
              why.errorCode(), "The loyalty choice cannot be used: %s".formatted(why));
        });
    PriceBreakdown breakdown = priced.order().breakdown();
    LoyaltyQuotes.Quote loyalty =
        priced.loyalty().orElseGet(() -> loyaltyQuotes.quote(priced.loyaltyRequest()));
    return new OrderQuote(
        breakdown,
        priced.fees().breakdown().serviceFee(),
        priced.fees().breakdown().charge(),
        priced.automatic().discounts(),
        priced
            .creditCardSurchargeRate()
            .map(rate ->
                CreditCardSurcharge.on(
                    CardFunding.CREDIT,
                    breakdown.subtotal().minus(breakdown.discount()),
                    List.of(rate))),
        pointsToEarn(loyalty));
  }

  /** The points the order would earn, or empty when nobody or not this customer earns any. */
  private static Optional<Integer> pointsToEarn(LoyaltyQuotes.Quote loyalty) {
    boolean left = loyalty.member() != null && loyalty.member().left();
    return loyalty.enabled() && !left ? Optional.of(loyalty.earn().total()) : Optional.empty();
  }

  /**
   * Checks and prices an order. A loyalty choice that cannot be used takes nothing off and is
   * reported in the result, because placing the order refuses it under the member's lock.
   *
   * @param request the order
   * @param customerId the signed-in customer, or empty for a guest
   * @param channel the website or the restaurant's app
   * @return the price and what it was worked out from
   * @throws DomainException with the cart's, coupon's, pricing's or this module's codes for a cart
   *     that cannot be ordered
   */
  PricedCheckout price(PlaceOrder request, Optional<UUID> customerId, OrderChannel channel) {
    CheckedCart checked = carts.check(request.cart());
    Charges charges = locations.charges(checked.locationId());
    requireAccepted(request.paymentMethod(), request.cart(), charges);
    requireLikelyTip(request.tip(), checked.subtotal());
    return priced(
        request,
        customerId,
        checked,
        charges,
        channel,
        AddedServiceCharge.NONE,
        automaticPricing.on(checked, timeZone(checked.locationId()), channel));
  }

  /**
   * Checks and prices an order that staff take (KAN-367), which the guest pays at the restaurant.
   *
   * @param request the order
   * @param serviceCharge what it is charged for service, as {@link #serviceCharge} says
   * @return the price and what it was worked out from
   * @throws DomainException with the cart's or pricing's codes for a cart that cannot be ordered
   */
  PricedCheckout priceAtTill(PlaceOrder request, AddedServiceCharge serviceCharge) {
    CheckedCart checked = carts.checkByStaff(request.cart());
    Charges charges = locations.charges(checked.locationId());
    return priced(
        request,
        Optional.empty(),
        checked,
        charges,
        OrderChannel.TILL,
        serviceCharge,
        automaticPricing.on(checked, timeZone(checked.locationId()), OrderChannel.TILL));
  }

  /**
   * What an order that staff take is charged for service by itself.
   *
   * @param order the order, with the number of its guests
   * @return the charge, or {@link AddedServiceCharge#NONE}
   */
  AddedServiceCharge serviceCharge(StaffOrder order) {
    Cart cart = order.order().cart();
    return serviceCharges.ofNew(cart.locationId(), cart.fulfillment(), order.table().guests());
  }

  /**
   * Prices an order that staff sold while their till had no connection (KAN-382): by today's menu,
   * and at the prices they sold it for. The till knows of no discount that comes off by itself, and
   * the guest paid what it asked for, so there is none.
   *
   * @param request the order
   * @param unitPrices what one of each line was sold for, or empty for the menu's price
   * @param serviceCharge what it is charged for service, as {@link #serviceCharge} says
   * @return both prices
   * @throws DomainException with the cart's or pricing's codes for a cart that cannot be ordered
   */
  PricedAsSold priceAsSold(
      PlaceOrder request, List<Optional<BigDecimal>> unitPrices, AddedServiceCharge serviceCharge) {
    CheckedCart checked = carts.checkSoldByStaff(request.cart());
    Charges charges = locations.charges(checked.locationId());
    PricedCheckout byMenu =
        priced(
            request,
            Optional.empty(),
            checked,
            charges,
            OrderChannel.TILL,
            serviceCharge,
            AppliedDiscounts.NONE);
    return new PricedAsSold(
        byMenu.fees().breakdown().charge(),
        priced(
            request,
            Optional.empty(),
            checked.soldAt(unitPrices),
            charges,
            OrderChannel.TILL,
            serviceCharge,
            AppliedDiscounts.NONE));
  }

  private PricedCheckout priced(
      PlaceOrder request,
      Optional<UUID> customerId,
      CheckedCart checked,
      Charges charges,
      OrderChannel channel,
      AddedServiceCharge serviceCharge,
      AppliedDiscounts fitting) {
    Cart cart = request.cart();
    UUID locationId = cart.locationId();
    Optional<DeliveryAddress> address = deliveryAddress(request, cart.fulfillment());
    var currency = checked.subtotal().currency();
    Money tip = pricing.tip(request.tip(), currency);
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
                        checked.lines().stream().map(CheckoutPricing::couponLine).toList(),
                        customerId
                            .flatMap(contacts::find)
                            .map(CustomerContacts.Contact::email)
                            .or(request::guestEmail))));
    coupon.ifPresent(quote -> requireMore(quote.discount(), fitting));
    // The guest gets the code or what comes off by itself, whichever saves more.
    AppliedDiscounts automatic = coupon.isPresent() ? AppliedDiscounts.NONE : fitting;
    Money automaticDiscount = new Money(automatic.total(), currency);
    List<PriceLine> priceLines = priceLines(checked, automatic);
    ZoneId timeZone = timeZone(locationId);
    Money couponDiscount = coupon.map(CouponQuote::discount).orElse(Money.zero(currency));
    LoyaltyQuotes.QuoteRequest loyaltyRequest =
        new LoyaltyQuotes.QuoteRequest(
            customerId.orElse(null),
            locationId,
            timeZone,
            // Rewards and item bonuses are about menu items; the subtotal still has them all.
            IntStream.range(0, priceLines.size())
                .filter(i -> checked.lines().get(i).itemId() != null)
                .mapToObj(i ->
                    loyaltyLine(
                        checked.lines().get(i),
                        priceLines.get(i),
                        automatic.lines().isEmpty() ? 0 : automatic.lines().get(i).units()))
                .toList(),
            checked.subtotal().minus(couponDiscount).minus(automaticDiscount),
            request.rewardId(),
            request.redeemPoints());
    boolean chose = request.rewardId() != null || request.redeemPoints() != 0;
    Optional<LoyaltyQuotes.Quote> loyalty =
        chose ? Optional.of(loyaltyQuotes.quote(loyaltyRequest)) : Optional.empty();
    Money loyaltyDiscount =
        loyalty
            .map(LoyaltyQuotes.Quote::selection)
            .filter(selection -> selection.error() == null)
            .map(LoyaltyQuotes.Selection::discount)
            .orElse(Money.zero(currency));
    PricedOrder priced =
        pricing.price(
            new PricingRequest(
                priceLines,
                cart.fulfillment(),
                new LocationCharges(
                    charges.taxRate(),
                    charges.restaurantFee(),
                    cart.fulfillment() == Fulfillment.DELIVERY,
                    checked.deliveryFee()),
                // Loyalty's discount comes off before tax, like the coupon's (ADR 0018).
                couponDiscount.plus(loyaltyDiscount),
                tip,
                serviceCharge.charge()));
    PriceBreakdown breakdown = priced.breakdown();
    boolean card = request.paymentMethod() == PaymentMethod.ONLINE;
    OrderFees orderFees =
        fees.fees(
            locationId,
            breakdown.subtotal().minus(breakdown.discount()),
            breakdown.total(),
            card,
            channel);
    if (card) {
      requireChargeable(orderFees.breakdown().charge());
    }
    return new PricedCheckout(
        checked,
        address,
        charges,
        timeZone,
        coupon,
        automatic,
        loyaltyRequest,
        loyalty,
        loyaltyDiscount,
        priced,
        orderFees,
        card ? fees.creditCardSurchargeRate(locationId) : Optional.empty());
  }

  /**
   * Refuses a code that saves the guest nothing more, so that no use of it is spent.
   *
   * @param coupon what the code takes off
   * @param fitting what comes off without it
   */
  static void requireMore(Money coupon, AppliedDiscounts fitting) {
    if (coupon.amount().compareTo(fitting.total()) <= 0) {
      throw new DomainException(
          CouponErrorCode.COUPON_SAVES_LESS,
          "%s already takes %s off this order."
              .formatted(
                  fitting.discounts().stream()
                      .map(AppliedDiscounts.Applied::name)
                      .collect(Collectors.joining(" and ")),
                  new Money(fitting.total(), coupon.currency()).amount().toPlainString()));
    }
  }

  private ZoneId timeZone(UUID locationId) {
    return profiles
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"))
        .timeZone();
  }

  /** The cart's lines with what comes off each by itself. */
  private static List<PriceLine> priceLines(CheckedCart checked, AppliedDiscounts automatic) {
    List<PriceLine> lines = checked.priceLines();
    return automatic.lines().isEmpty()
        ? lines
        : IntStream.range(0, lines.size())
            .mapToObj(i -> lines.get(i).withOff(automatic.lines().get(i).amount()))
            .toList();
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
          case CASH_AT_TILL,
              CARD_AT_TILL,
              GRUBHUB,
              DOORDASH,
              UBER_EATS,
              CUSTOM_TENDER,
              GIFT_CARD,
              SPLIT,
              ELSEWHERE ->
              false;
        };
    if (!accepted && method == PaymentMethod.ONLINE) {
      throw new DomainException(
          OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED,
          "This location cannot take card payments right now");
    }
    if (!accepted) {
      throw new DomainException(
          OrderErrorCode.PAYMENT_METHOD_NOT_ACCEPTED,
          "This location does not take %s for %s orders"
              .formatted(
                  method.name().toLowerCase(Locale.ROOT).replace('_', ' '),
                  fulfillment.name().toLowerCase(Locale.ROOT)));
    }
  }

  /** Refuses a customer's tip that is more than the food costs, unless it is a small one anyway. */
  private void requireLikelyTip(BigDecimal tip, Money subtotal) {
    BigDecimal most = limits.maxTip().max(subtotal.amount());
    if (tip.compareTo(most) > 0) {
      String amount = new Money(most, subtotal.currency()).amount().toPlainString();
      DomainException refusal =
          new DomainException(
              PricingErrorCode.TIP_TOO_HIGH, "The tip can be at most %s".formatted(amount));
      refusal.getBody().setProperty("maxTip", amount);
      throw refusal;
    }
  }

  /**
   * Refuses a total a card cannot be charged, before an order is placed that could never be paid. A
   * total of zero needs no card.
   */
  private static void requireChargeable(Money charge) {
    Money minimum = CardMinimum.of(charge.currency());
    if (charge.amount().signum() > 0 && minimum.isGreaterThan(charge)) {
      throw new DomainException(
          OrderErrorCode.ORDER_BELOW_CARD_MINIMUM,
          "A card payment starts at %s %s. Add an item or choose another way to pay."
              .formatted(minimum.amount().toPlainString(), charge.currency().getCurrencyCode()));
    }
  }

  private static Optional<DeliveryAddress> deliveryAddress(
      PlaceOrder request, Fulfillment fulfillment) {
    if (fulfillment != Fulfillment.DELIVERY) {
      return Optional.empty();
    }
    Cart.Delivery place = request.cart().delivery();
    if (place == null || place.address() == null) {
      throw new DomainException(
          OrderErrorCode.DELIVERY_ADDRESS_MISSING, "Give the street address to deliver to");
    }
    return Optional.of(DeliveryAddress.of(place.address(), request.deliveryInstructions()));
  }

  /** A dish after what comes off it by itself, so a reward never takes the same money again. */
  private static LoyaltyQuotes.PricedLine loyaltyLine(
      CheckedCart.Line line, PriceLine priced, int discounted) {
    Money net = priced.lineTotal().minus(priced.off());
    return new LoyaltyQuotes.PricedLine(
        line.itemId(),
        line.quantity(),
        AutomaticPricing.one(line.itemPrice(), net, line.quantity(), discounted),
        net);
  }

  private static CouponLine couponLine(CheckedCart.Line line) {
    return new CouponLine(
        line.itemId(), line.categoryId(), line.itemPrice(), line.priceLine().lineTotal());
  }

  /**
   * What an order would cost.
   *
   * @param breakdown the money parts before the service fee
   * @param serviceFee the Dishpatch fee the customer pays on top; zero when there is none
   * @param total what the customer pays, the service fee included and the credit card surcharge not
   * @param automatic what comes off by itself, as parts of the discount
   * @param creditCardSurcharge what a credit card would add to the total, or empty when the order
   *     carries no surcharge
   * @param pointsToEarn the loyalty points the order would earn, a new member's welcome bonus left
   *     out; empty when the program does not run here or the customer left it
   */
  public record OrderQuote(
      PriceBreakdown breakdown,
      Money serviceFee,
      Money total,
      List<AppliedDiscounts.Applied> automatic,
      Optional<CreditCardSurcharge> creditCardSurcharge,
      Optional<Integer> pointsToEarn) {}

  /**
   * An order that staff already sold.
   *
   * @param menuTotal what today's menu asks for it
   * @param sold the order at the prices it was sold for
   */
  record PricedAsSold(Money menuTotal, PricedCheckout sold) {}

  /**
   * A checked cart with its price and what the price was worked out from.
   *
   * @param cart the cart with today's names and prices
   * @param deliveryAddress where to deliver, or empty for pickup
   * @param charges the location's charges
   * @param timeZone the location's time zone
   * @param coupon the coupon and its discount, when one was given
   * @param automatic what comes off by itself; nothing beside a coupon
   * @param loyaltyRequest the cart as loyalty reads it
   * @param loyalty loyalty's quote, when the customer chose a reward or points
   * @param loyaltyDiscount what the reward or points take off; zero for none
   * @param order the priced order
   * @param fees the online fees
   * @param creditCardSurchargeRate the rate a credit card pays, when the order carries one
   */
  record PricedCheckout(
      CheckedCart cart,
      Optional<DeliveryAddress> deliveryAddress,
      Charges charges,
      ZoneId timeZone,
      Optional<CouponQuote> coupon,
      AppliedDiscounts automatic,
      LoyaltyQuotes.QuoteRequest loyaltyRequest,
      Optional<LoyaltyQuotes.Quote> loyalty,
      Money loyaltyDiscount,
      PricedOrder order,
      OrderFees fees,
      Optional<BigDecimal> creditCardSurchargeRate) {

    /** Why the reward or points cannot be used, or empty when they can or none was chosen. */
    Optional<LoyaltyQuotes.Unavailable> loyaltyRefusal() {
      return loyalty.map(LoyaltyQuotes.Quote::selection).map(LoyaltyQuotes.Selection::error);
    }
  }
}
