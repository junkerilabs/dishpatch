package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderReferences;
import dev.manish.dishpatch.order.OrderTenders;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.TillMoney;
import dev.manish.dishpatch.order.domain.DeliveryAddress;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.OrderLineModifier;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.UsedRewards;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderRepository.OrderNumber;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Builds {@link OrderView}s, and looks up order numbers, from the order tables. */
@Service
class OrderViews implements OrderLookup, OrderReferences {

  private final OrderRepository orders;
  private final CustomerContacts customers;
  private final OrderTenders tenders;

  /**
   * Creates the service.
   *
   * @param orders reads orders with their lines
   * @param customers reads signed-in customers' names
   * @param tenders reads what tills took for an order
   */
  OrderViews(OrderRepository orders, CustomerContacts customers, OrderTenders tenders) {
    this.orders = orders;
    this.customers = customers;
    this.tenders = tenders;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<OrderView> find(UUID orderId) {
    return orders.findById(orderId).map(OrderViews::view);
  }

  @Override
  public Optional<String> customerName(OrderView order) {
    return order
        .guest()
        .filter(guest -> !guest.isErased())
        .flatMap(OrderView.Guest::name)
        .or(() -> order.customerId().flatMap(this::accountName));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<String> paymentMethod(UUID orderId) {
    return orders
        .findById(orderId)
        .map(order -> order.getPaymentMethod().name().toLowerCase(Locale.ROOT).replace('_', ' '));
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TillMoney> tillMoney(UUID orderId) {
    return orders
        .findById(orderId)
        .filter(order -> order.getPaymentMethod().isTakenAtTill())
        .map(order ->
            new TillMoney(
                tenders.find(orderId),
                order.getHeldAtTill().amount().signum() > 0
                    ? order.getDue()
                    : Money.zero(order.getTotal().currency()),
                order.getGiveBack()));
  }

  private Optional<String> accountName(UUID customerId) {
    return Optional.ofNullable(customers.people(Set.of(customerId)).get(customerId))
        .map(CustomerContacts.Person::name);
  }

  @Override
  @Transactional(readOnly = true)
  public Map<UUID, String> numbersOf(Collection<UUID> orderIds) {
    if (orderIds.isEmpty()) {
      return Map.of();
    }
    return orders.findNumbersByIdIn(orderIds).stream()
        .collect(Collectors.toMap(OrderNumber::id, OrderNumber::orderNumber));
  }

  static OrderView view(Order order) {
    PriceBreakdown parts = order.getBreakdown();
    Optional<UUID> customerId = Optional.empty();
    Optional<OrderView.Guest> guest = Optional.empty();
    switch (order.getCustomer()) {
      case OrderCustomer.SignedIn signedIn -> customerId = Optional.of(signedIn.userId());
      case OrderCustomer.Guest g ->
          guest = Optional.of(new OrderView.Guest(g.name(), g.email(), g.phone()));
      case OrderCustomer.WalkIn w ->
          guest = Optional.of(new OrderView.Guest(w.name(), w.email(), w.phone()));
    }
    return new OrderView(
        order.getId(),
        order.getLocationId(),
        order.getOrderNumber(),
        order.getStatus(),
        order.getPlacedAt(),
        order.getRequestedTime(),
        order.getKitchenAt(),
        order.getCateringDate().isPresent(),
        customerId,
        guest,
        order.getDeliveryAddress().map(OrderViews::address),
        lines(order),
        new OrderView.Totals(
            parts.subtotal(),
            parts.discount(),
            parts.tax(),
            parts.restaurantFee(),
            order.getFees().serviceFee(),
            order.getFees().creditCardSurcharge(),
            parts.deliveryFee(),
            parts.tip(),
            order.getTotal(),
            order.getRefundedAmount(),
            parts.serviceCharge(),
            order
                .getTaxExemption()
                .map(exempt -> new OrderView.TaxExempt(exempt.name(), exempt.number())),
            rewards(order),
            order.creditCardWouldAdd(),
            order.getAutomaticDiscounts().stream()
                .map(off ->
                    new OrderView.AutomaticOff(
                        off.name(), off.amount(), 0, off.offer().forWholeOrder()))
                .toList()),
        payment(order),
        order.getSpecialInstructions().orElse(""),
        order.getSource(),
        order.getFulfillment(),
        order.getLabel(),
        lastChange(order),
        order.getSeating());
  }

  private static List<OrderView.RewardOff> rewards(Order order) {
    UsedRewards used = order.getUsedRewards();
    Currency currency = order.getTotal().currency();
    List<OrderView.RewardOff> off = new ArrayList<>();
    if (used.couponDiscount() != null) {
      off.add(
          new OrderView.RewardOff(
              OrderView.RewardOff.Kind.COUPON,
              order.getCoupon().map(NewOrder.AppliedCoupon::code).orElse(""),
              0,
              new Money(used.couponDiscount(), currency)));
    }
    if (used.points() != null) {
      off.add(
          new OrderView.RewardOff(
              used.reward() == null
                  ? OrderView.RewardOff.Kind.POINTS
                  : OrderView.RewardOff.Kind.REWARD,
              Objects.requireNonNullElse(used.reward(), ""),
              used.points(),
              new Money(used.loyaltyDiscount(), currency)));
    }
    return off;
  }

  /**
   * How far the order's payment is, as other modules see it.
   *
   * @param order the order
   * @return the payment
   */
  static OrderView.Payment payment(Order order) {
    return switch (order.getPaymentStatus()) {
      case PAID -> OrderView.Payment.PAID;
      case PARTIALLY_REFUNDED -> OrderView.Payment.PARTIALLY_REFUNDED;
      case REFUNDED -> OrderView.Payment.REFUNDED;
      case PENDING, FAILED ->
          order.getPaymentMethod() == PaymentMethod.ONLINE
              ? OrderView.Payment.AWAITING_CARD_PAYMENT
              : OrderView.Payment.CASH_DUE;
    };
  }

  private static OrderView.Address address(DeliveryAddress address) {
    return new OrderView.Address(
        address.line1(),
        Objects.toString(address.line2(), ""),
        address.city(),
        address.region(),
        address.postalCode(),
        address.countryCode(),
        Objects.toString(address.instructions(), ""));
  }

  /**
   * An order's lines as other modules and the order screens see them.
   *
   * @param order the order
   * @return the lines, without those that staff took off
   */
  static List<OrderView.Line> lines(Order order) {
    return order.getLines().stream().map(line -> line(line, order.getChangedAt())).toList();
  }

  /**
   * What staff changed last.
   *
   * @param order the order
   * @return the change, or empty when the order is as it was placed
   */
  static Optional<OrderView.LastChange> lastChange(Order order) {
    return order
        .getChangedAt()
        .map(at ->
            new OrderView.LastChange(
                at,
                order.getLinesRemovedLast().stream()
                    .map(line -> line(line, Optional.of(at)))
                    .toList()));
  }

  /**
   * One line as other modules and the order screens see it.
   *
   * @param line the line
   * @param changedAt when staff last changed the order, or empty when they did not
   * @return the line as it was when the order was placed or changed
   */
  private static OrderView.Line line(OrderLine line, Optional<Instant> changedAt) {
    return new OrderView.Line(
        line.getId(),
        line.getMenuItemId().orElse(null),
        line.getItemName(),
        line.getQuantity(),
        line.getRefundedQuantity(),
        line.getUnitPrice(),
        line.getLineTotal(),
        line.getModifiers().stream().map(OrderViews::modifier).toList(),
        line.getSpecialInstructions().orElse(""),
        line.getStation(),
        changedAt.filter(line::isChangedAt).flatMap(at -> line.getChange()),
        line.getService(),
        line.getStaffDiscount()
            .map(given ->
                new OrderView.LineOff(
                    given.amount(),
                    given.kind(),
                    given.value(),
                    given.units(),
                    given.reason().name(),
                    given.note())),
        line.getAutomaticDiscountName()
            .map(name ->
                new OrderView.AutomaticOff(
                    name, line.getAutomaticDiscount(), line.getAutomaticDiscountUnits(), false)));
  }

  private static OrderView.Modifier modifier(OrderLineModifier modifier) {
    return new OrderView.Modifier(
        modifier.getModifierChoiceId().orElse(null),
        modifier.getGroupName(),
        modifier.getChoiceName(),
        modifier.getPriceDelta());
  }
}
