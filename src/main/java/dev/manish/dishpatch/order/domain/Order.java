package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.menu.DiningRooms.Seat;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.Seating;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.ChargedElsewhere;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.LocationCharges;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.PricedOrder;
import dev.manish.dishpatch.pricing.PricingRequest;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.SQLRestriction;
import org.hibernate.type.SqlTypes;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.DomainEvents;

/**
 * A placed order: who ordered, how it is fulfilled and paid, its money parts and its lines as they
 * were when it was placed. The total is stored and always equals the sum of the parts, the online
 * ordering fee included (BR-013, KAN-230).
 *
 * <p>Status changes come with the state machine (KAN-98); payments and refunds with Phase 6.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
// ORDER is a keyword in JPQL, so queries name the entity CustomerOrder.
@Entity(name = "CustomerOrder")
@Table(name = "orders")
public class Order extends TenantOwnedEntity {

  /** How many orders' lines, or lines' modifiers, one query reads for a page (KAN-315). */
  static final int LINES_BATCH = 100;

  @Column(nullable = false)
  private UUID locationId;

  @Column(nullable = false)
  private String orderNumber;

  private UUID customerId;

  private String guestName;

  private String guestEmail;

  private String guestPhone;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private Fulfillment fulfillment;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private OrderStatus status;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private PaymentMethod paymentMethod;

  // Which of the location's own ways to pay, and what it was called then (KAN-461).
  // The sales report groups by it in SQL.
  @SuppressWarnings("UnusedVariable")
  private UUID customTenderId;

  private String customTenderName;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private PaymentStatus paymentStatus;

  @Column(nullable = false)
  private Currency currency;

  @Column(nullable = false)
  private BigDecimal taxRate;

  @Column(nullable = false)
  private BigDecimal subtotal;

  @Column(nullable = false)
  private BigDecimal discount;

  @Column(nullable = false)
  private BigDecimal tax;

  @Column(nullable = false)
  private BigDecimal restaurantFee;

  @Column(nullable = false)
  private BigDecimal deliveryFee;

  @Column(nullable = false)
  private BigDecimal tip;

  @Column(nullable = false)
  private BigDecimal serviceCharge;

  @Embedded private AddedServiceCharge addedServiceCharge = AddedServiceCharge.NONE;

  @Column(nullable = false, updatable = false)
  private BigDecimal onlineOrderingFee;

  @Column(nullable = false)
  private BigDecimal total;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private FeePayer feePayer;

  @Column(nullable = false, updatable = false)
  private BigDecimal dishpatchFee;

  @Enumerated(EnumType.STRING)
  @Column(updatable = false)
  private DishpatchFee.NoFee noDishpatchFeeReason;

  @Column(updatable = false)
  private UUID planId;

  @Column(nullable = false, updatable = false)
  private BigDecimal processingRate;

  // The credit card surcharge (KAN-238): the rate disclosed at checkout and its base are kept when
  // the order is placed; the card's funding and the amount once the card is known, before payment.
  private BigDecimal surchargeRate;

  private BigDecimal surchargeBase;

  @Enumerated(EnumType.STRING)
  private CardFunding cardFunding;

  @Column(nullable = false)
  private BigDecimal creditCardSurcharge;

  @Column(nullable = false, updatable = false)
  private BigDecimal processingFixedFee;

  @Column(nullable = false, updatable = false)
  private BigDecimal estimatedProcessingFee;

  @Column(nullable = false)
  private BigDecimal refundedAmount;

  // What tills hold while that is not the total: the parts paid so far, or what was paid before
  // staff changed the dishes. Zero on an order paid in one go before the column existed.
  @Column(nullable = false)
  private BigDecimal tillPaid;

  private UUID couponId;

  private String couponCode;

  private String specialInstructions;

  private String label;

  // Where the guests sit, with the table's name then, and how many they are (KAN-485).
  private UUID tableId;

  private String tableName;

  private Integer guests;

  // Since when they are there, who serves them when not whoever took the order, and when they got
  // the bill.
  private Instant seatedAt;

  private UUID serverId;

  private Instant billedAt;

  @Embedded private DeliveryAddress deliveryAddress;

  @Embedded private GivenDiscount staffDiscount;

  // What staff took off single lines, which is part of the discount too.
  @Column(nullable = false)
  private BigDecimal lineDiscounts = BigDecimal.ZERO;

  @Embedded private TaxExemption taxExemption;

  @Embedded private UsedRewards usedRewards;

  @Embedded private TakenOffline takenOffline;

  // What came off by itself, with the terms of then; its amounts lie on the lines.
  @JdbcTypeCode(SqlTypes.JSON)
  private List<AppliedDiscounts.Applied> automaticDiscounts;

  @Column(nullable = false, updatable = false)
  private boolean autoAccept;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private OrderChannel channel;

  @Column(updatable = false)
  private UUID takenBy;

  @Column(updatable = false)
  private UUID deviceId;

  // Of an order from outside only (KAN-436): what it is called there, and how far it was read.
  @Column(updatable = false)
  private String externalId;

  @Column(updatable = false)
  private String externalNumber;

  private Long externalRevision;

  private String externalAddress;

  private String externalGuest;

  @Column(nullable = false)
  private boolean externalDelivered;

  @Column(nullable = false)
  private Instant placedAt;

  private Instant requestedTime;

  private Instant kitchenAt;

  private LocalDate cateringDate;

  @Column(nullable = false)
  private int sweepAttempts;

  private Instant sweepNextCheckAt;

  @OneToMany(mappedBy = "order", cascade = CascadeType.ALL)
  @OrderBy("lineNumber")
  @BatchSize(size = LINES_BATCH)
  @SQLRestriction("coalesce(change, '') <> 'REMOVED'")
  private List<OrderLine> lines = new ArrayList<>();

  // What staff took off again. It counts for nothing and stays as the record of it.
  @OneToMany(mappedBy = "order")
  @OrderBy("lineNumber")
  @BatchSize(size = LINES_BATCH)
  @SQLRestriction("change = 'REMOVED'")
  private List<OrderLine> removedLines = new ArrayList<>();

  private Instant changedAt;

  /** Written by the kitchen's program beside the entity, so that nobody's change has to wait. */
  @Column(insertable = false, updatable = false)
  private Instant kitchenReceivedAt;

  // The check that has the dishes of this one, since staff put the two together.
  private UUID joinedIntoId;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Order() {}

  /**
   * The order's own columns; {@link #place} adds the lines.
   *
   * @param order everything the order is written from
   */
  private Order(NewOrder order) {
    this.locationId = order.locationId();
    this.orderNumber = order.orderNumber();
    switch (order.customer()) {
      case OrderCustomer.SignedIn signedIn -> this.customerId = signedIn.userId();
      case OrderCustomer.Guest guest -> {
        this.guestName = guest.name();
        this.guestEmail = guest.email();
        this.guestPhone = guest.phone();
      }
      case OrderCustomer.WalkIn walkIn -> {
        this.guestName = walkIn.name().orElse(null);
        this.guestEmail = walkIn.email().orElse(null);
        this.guestPhone = walkIn.phone().orElse(null);
      }
    }
    this.fulfillment = order.fulfillment();
    this.deliveryAddress = order.deliveryAddress().orElse(null);
    seat(order.seating(), order.label());
    this.status = OrderStatus.PENDING;
    this.paymentMethod = order.paymentMethod();
    this.paymentStatus = PaymentStatus.PENDING;
    PriceBreakdown breakdown = order.breakdown();
    this.currency = breakdown.total().currency();
    this.taxRate = order.taxRate();
    this.subtotal = breakdown.subtotal().amount();
    this.discount = breakdown.discount().amount();
    this.tax = breakdown.tax().amount();
    this.restaurantFee = breakdown.restaurantFee().amount();
    this.deliveryFee = breakdown.deliveryFee().amount();
    this.tip = breakdown.tip().amount();
    this.serviceCharge = breakdown.serviceCharge().amount();
    this.addedServiceCharge = order.serviceCharge();
    FeeBreakdown fees = order.fees();
    this.onlineOrderingFee = fees.serviceFee().amount();
    this.total = fees.charge().amount();
    this.creditCardSurcharge = fees.creditCardSurcharge().amount();
    this.feePayer = fees.payer();
    this.dishpatchFee = fees.dishpatchFee().amount();
    this.noDishpatchFeeReason = fees.noDishpatchFee().orElse(null);
    this.planId = order.planId().orElse(null);
    this.processingRate = fees.processing().rate();
    this.processingFixedFee = fees.processing().fixedFee().amount();
    this.estimatedProcessingFee = fees.estimatedProcessingFee().amount();
    this.refundedAmount = BigDecimal.ZERO.setScale(2);
    this.tillPaid = BigDecimal.ZERO.setScale(2);
    order
        .coupon()
        .ifPresent(coupon -> {
          this.couponId = coupon.couponId();
          this.couponCode = coupon.code();
        });
    this.specialInstructions =
        order.specialInstructions().isBlank() ? null : order.specialInstructions();
    this.autoAccept = order.autoAccept();
    this.channel = order.source().channel();
    this.takenBy = order.source().takenBy().orElse(null);
    this.deviceId = order.source().device().orElse(null);
    order
        .source()
        .external()
        .ifPresent(external -> {
          this.externalId = external.id();
          this.externalNumber = external.number();
          this.externalRevision = 0L;
          this.externalDelivered = external.delivered();
        });
    this.placedAt = order.placedAt();
    this.takenOffline = order.takenOffline().orElse(null);
    this.requestedTime = order.schedule().map(NewOrder.Schedule::requestedTime).orElse(null);
    this.kitchenAt = order.schedule().map(NewOrder.Schedule::kitchenAt).orElse(null);
    this.cateringDate = order.schedule().flatMap(NewOrder.Schedule::cateringDate).orElse(null);
  }

  /**
   * A new pending order with its payment still pending, and its lines.
   *
   * @param order everything the order is written from
   * @return the order, not yet saved
   */
  public static Order place(NewOrder order) {
    Order placed = new Order(order);
    for (int i = 0; i < order.lines().size(); i++) {
      placed.lines.add(new OrderLine(placed, i + 1, order.lines().get(i)));
    }
    placed.useAutomatic(order.automatic());
    return placed;
  }

  /**
   * The location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The readable order number, unique at the location.
   *
   * @return the order number
   */
  public String getOrderNumber() {
    return orderNumber;
  }

  /**
   * Who the order is for.
   *
   * @return the signed-in customer, the guest, or whoever staff took it for
   */
  public OrderCustomer getCustomer() {
    if (customerId != null) {
      return new OrderCustomer.SignedIn(customerId);
    }
    return channel == OrderChannel.TILL || channel.isExternal()
        ? new OrderCustomer.WalkIn(
            Optional.ofNullable(guestName),
            Optional.ofNullable(guestEmail),
            Optional.ofNullable(guestPhone))
        : new OrderCustomer.Guest(guestName, guestEmail, guestPhone);
  }

  /**
   * Pickup, delivery or for here.
   *
   * @return the fulfillment
   */
  public Fulfillment getFulfillment() {
    return fulfillment;
  }

  /**
   * What staff call the order by, such as a name (KAN-366): what they typed, or else its table, so
   * that every screen and printout shows one.
   *
   * @return the label, or empty when it has neither
   */
  public Optional<String> getLabel() {
    return Optional.ofNullable(label).or(() -> getSeating().tableLabel());
  }

  /**
   * Where the guests sit and how many they are (KAN-485).
   *
   * @return the table and the number of guests, each empty when staff named none
   */
  public Seating getSeating() {
    return new Seating(
        Optional.ofNullable(tableId).map(id -> new Seat(id, tableName)),
        Optional.ofNullable(guests));
  }

  /**
   * Moves the guests to another table, or counts them again.
   *
   * @param seating where they sit now and how many they are
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_SEATABLE} when nobody eats in, or
   *     the order is closed
   */
  public void moveGuests(Seating seating) {
    if (!isOpen() || (seating.table().isPresent() && fulfillment != Fulfillment.FOR_HERE)) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_SEATABLE, "Only the guests of an open order to eat in sit down");
    }
    seat(seating, Optional.ofNullable(label));
  }

  /**
   * Takes over since when the guests are at their table.
   *
   * @param since when they sat down
   * @param server who serves them, or empty for whoever took the order
   */
  public void sitDown(Instant since, Optional<UUID> server) {
    seatedAt = Objects.requireNonNull(since, "since");
    server.ifPresent(this::servedBy);
  }

  /**
   * Gives the table to another server.
   *
   * @param server who serves its guests from now on
   */
  public void servedBy(UUID server) {
    serverId = Objects.requireNonNull(server, "server");
  }

  /**
   * What staff see of the visit besides the order.
   *
   * @return the visit, or empty for an order without a table
   */
  public Optional<TableVisit> getVisit() {
    return tableId == null
        ? Optional.empty()
        : Optional.of(
            new TableVisit(
                Objects.requireNonNullElse(seatedAt, placedAt),
                Optional.ofNullable(serverId).or(() -> Optional.ofNullable(takenBy)),
                Optional.ofNullable(billedAt)));
  }

  /**
   * Notes that the guests got the bill, or that they did not.
   *
   * @param at when, or empty for not yet
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_SEATABLE} when the order is closed
   */
  public void giveBill(Optional<Instant> at) {
    requireOpen();
    billedAt = at.orElse(null);
  }

  /**
   * Notes which dishes were taken out to the table, or that they were not. One that is still held
   * is not there to take out.
   *
   * @param lineIds the lines
   * @param at when, or empty for not yet
   * @return the lines that changed
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_SEATABLE} when the order is closed
   */
  public List<OrderLine> takeOut(Set<UUID> lineIds, Optional<Instant> at) {
    requireOpen();
    List<OrderLine> changed =
        lines.stream()
            .filter(line -> lineIds.contains(line.getId()) && !line.isHeld())
            .filter(line -> line.getService().servedAt().isPresent() != at.isPresent())
            .toList();
    changed.forEach(line -> line.takeOut(at.orElse(null)));
    return changed;
  }

  private void requireOpen() {
    if (!isOpen()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_SEATABLE, "This order is closed: its guests are gone");
    }
  }

  /** A client that knows no tables sends the table's name back as the label; it stays the table. */
  private void seat(Seating seating, Optional<String> typed) {
    tableId = seating.table().map(Seat::tableId).orElse(null);
    tableName = seating.table().map(Seat::name).orElse(null);
    guests = seating.guests().orElse(null);
    label =
        typed.filter(text -> !seating.tableLabel().filter(text::equals).isPresent()).orElse(null);
  }

  /**
   * Whether staff are still busy with the order.
   *
   * @return false once it was handed over or cancelled
   */
  public boolean isOpen() {
    return switch (status) {
      case PENDING, CONFIRMED, PREPARING, READY_FOR_PICKUP, READY -> true;
      case OUT_FOR_DELIVERY, PICKED_UP, DELIVERED, SERVED, CANCELLED -> false;
    };
  }

  /**
   * Whether a dish still waits for staff to send its course (KAN-486).
   *
   * @return true while the kitchen has not got the whole order
   */
  public boolean isHolding() {
    return lines.stream().anyMatch(OrderLine::isHeld);
  }

  /**
   * Gives the held dishes of a course to the kitchen.
   *
   * @param courseId the course
   * @param now when
   * @return the dishes, at least one
   * @throws DomainException with {@link OrderErrorCode#ORDER_COURSE_NOT_HELD} when the order is
   *     closed or holds nothing of the course
   */
  public List<OrderLine> sendCourse(UUID courseId, Instant now) {
    List<OrderLine> course =
        lines.stream()
            .filter(OrderLine::isHeld)
            .filter(line ->
                line.getService().course().filter(of -> of.id().equals(courseId)).isPresent())
            .toList();
    if (!isOpen() || course.isEmpty()) {
      throw new DomainException(
          OrderErrorCode.ORDER_COURSE_NOT_HELD, "The kitchen has this course already");
    }
    course.forEach(line -> line.send(now));
    changedAt = now;
    return course;
  }

  /**
   * Where a delivery order goes.
   *
   * @return the address, or empty for any other order
   */
  public Optional<DeliveryAddress> getDeliveryAddress() {
    return Optional.ofNullable(deliveryAddress);
  }

  /**
   * The order's status.
   *
   * @return the status
   */
  public OrderStatus getStatus() {
    return status;
  }

  /**
   * How the customer pays.
   *
   * @return the payment method
   */
  public PaymentMethod getPaymentMethod() {
    return paymentMethod;
  }

  /**
   * What the location's own way to pay was called when this order was paid with it (KAN-461).
   *
   * @return the name, or empty for another way to pay
   */
  public Optional<String> getCustomTenderName() {
    return Optional.ofNullable(customTenderName);
  }

  /**
   * Where the payment stands.
   *
   * @return the payment status
   */
  public PaymentStatus getPaymentStatus() {
    return paymentStatus;
  }

  /**
   * The tax rate the order was priced with.
   *
   * @return the rate as a fraction
   */
  public BigDecimal getTaxRate() {
    return taxRate;
  }

  /**
   * The order's money parts as stored.
   *
   * @return the breakdown, whose total plus the online ordering fee equals the stored total
   */
  public PriceBreakdown getBreakdown() {
    return new PriceBreakdown(
        money(subtotal),
        money(discount),
        money(tax),
        money(restaurantFee),
        money(deliveryFee),
        money(tip),
        money(serviceCharge));
  }

  /**
   * The service charge, whose amount is in {@link #getBreakdown}.
   *
   * @return the charge, that it was taken off, or {@link AddedServiceCharge#NONE}
   */
  public AddedServiceCharge getServiceCharge() {
    return addedServiceCharge;
  }

  /**
   * Puts a service charge on the order, or takes it off. The caller prices the order again right
   * after, with {@link #repriceChanged}.
   *
   * @param charge the charge
   */
  public void chargeForService(AddedServiceCharge charge) {
    addedServiceCharge = Objects.requireNonNull(charge, "charge");
  }

  /**
   * The tax on the food and drink alone, which a refund of a dish gives its share of.
   *
   * @return the tax less what the service charge adds to it
   */
  public Money getFoodTax() {
    return money(
        addedServiceCharge.taxed()
            ? lines.stream().map(OrderLine::getTaxShare).reduce(BigDecimal.ZERO, BigDecimal::add)
            : tax);
  }

  /**
   * What the customer paid on top of the breakdown's total for ordering online, shown as "Service
   * fee" (KAN-230).
   *
   * @return the online ordering fee; zero when there is none
   */
  public Money getOnlineOrderingFee() {
    return money(onlineOrderingFee);
  }

  /**
   * The fees as they were worked out when the order was placed (KAN-230). Refunds and the
   * application fee read these, never the location's current setting.
   *
   * @return the fee snapshot
   */
  public FeeBreakdown getFees() {
    return new FeeBreakdown(
        feePayer,
        money(onlineOrderingFee),
        money(dishpatchFee),
        Optional.ofNullable(noDishpatchFeeReason),
        new ProcessingFee(processingRate.stripTrailingZeros(), money(processingFixedFee)),
        // The base is what the order cost before its online fees, so it is not stored.
        money(total.subtract(onlineOrderingFee).subtract(creditCardSurcharge)),
        money(estimatedProcessingFee),
        money(creditCardSurcharge),
        getCreditCardSurcharge());
  }

  /**
   * Offers a credit card surcharge on this order at the rate its checkout disclosed (KAN-238). The
   * card is surcharged only once it is known to be a credit card, before it is charged.
   *
   * @param rate the rate, as a fraction, such as {@code 0.029}
   * @throws IllegalStateException if the order is not paid online by card, or was already offered
   *     one
   * @throws IllegalArgumentException if the rate is not above zero and below one
   */
  public void offerCreditCardSurcharge(BigDecimal rate) {
    if (paymentMethod != PaymentMethod.ONLINE || surchargeRate != null) {
      throw new IllegalStateException("Only a new card order can be offered a surcharge");
    }
    if (rate.signum() <= 0 || rate.compareTo(BigDecimal.ONE) >= 0) {
      throw new IllegalArgumentException("A surcharge rate must be above 0 and below 1");
    }
    this.surchargeRate = rate;
    this.surchargeBase = subtotal.subtract(discount);
  }

  /**
   * The rate a credit card is surcharged on this order, as its checkout disclosed it.
   *
   * @return the rate, or empty when the order carries no surcharge
   */
  public Optional<BigDecimal> getCreditCardSurchargeRate() {
    return Optional.ofNullable(surchargeRate).map(BigDecimal::stripTrailingZeros);
  }

  /**
   * Charges the surcharge for the card about to pay (KAN-238): a credit card adds the offered rate
   * on the food subtotal after discounts; any other card adds none. A card tried after another
   * replaces its surcharge, and the total follows.
   *
   * @param funding how the card is funded, as Stripe reports it
   * @return the surcharge, zero for a card that is not a credit card
   * @throws IllegalStateException if the order offers no surcharge, or its payment already arrived
   */
  public CreditCardSurcharge chargeCreditCardSurcharge(CardFunding funding) {
    Objects.requireNonNull(funding, "funding");
    if (surchargeRate == null) {
      throw new IllegalStateException("This order offers no credit card surcharge");
    }
    if (paymentStatus != PaymentStatus.PENDING && paymentStatus != PaymentStatus.FAILED) {
      throw new IllegalStateException("The order's payment already arrived");
    }
    Money base = money(surchargeBase);
    CreditCardSurcharge surcharge = CreditCardSurcharge.on(funding, base, List.of(surchargeRate));
    this.total = total.subtract(creditCardSurcharge).add(surcharge.amount().amount());
    this.creditCardSurcharge = surcharge.amount().amount();
    this.cardFunding = funding;
    return surcharge;
  }

  /**
   * What a credit card would add to an order that still waits for its payment.
   *
   * @return the surcharge, or empty when the order offers none or is paid
   */
  public Optional<CreditCardSurcharge> creditCardWouldAdd() {
    if (surchargeRate == null
        || status == OrderStatus.CANCELLED
        || (paymentStatus != PaymentStatus.PENDING && paymentStatus != PaymentStatus.FAILED)) {
      return Optional.empty();
    }
    return Optional.of(
        CreditCardSurcharge.on(
            CardFunding.CREDIT, money(surchargeBase), List.of(surchargeRate.stripTrailingZeros())));
  }

  /**
   * The surcharge the order's card carries, as its snapshot.
   *
   * @return the surcharge, or empty before a card was known or when the order offers none
   */
  public Optional<CreditCardSurcharge> getCreditCardSurcharge() {
    if (surchargeRate == null || cardFunding == null) {
      return Optional.empty();
    }
    BigDecimal applied =
        cardFunding.surchargeable() ? surchargeRate.stripTrailingZeros() : BigDecimal.ZERO;
    return Optional.of(
        new CreditCardSurcharge(
            cardFunding, applied, money(surchargeBase), money(creditCardSurcharge)));
  }

  /**
   * The location's plan when the order was placed.
   *
   * @return the plan, or empty when it had none
   */
  public Optional<UUID> getPlanId() {
    return Optional.ofNullable(planId);
  }

  /**
   * What the customer pays: the breakdown's total plus the online ordering fee.
   *
   * @return the total
   */
  public Money getTotal() {
    return money(total);
  }

  /**
   * How much has been refunded.
   *
   * @return the refunded amount
   */
  public Money getRefundedAmount() {
    return money(refundedAmount);
  }

  /**
   * The coupon used.
   *
   * @return the coupon, or empty when none was used
   */
  public Optional<NewOrder.AppliedCoupon> getCoupon() {
    return couponId == null
        ? Optional.empty()
        : Optional.of(new NewOrder.AppliedCoupon(couponId, couponCode));
  }

  /**
   * The customer's note for the whole order.
   *
   * @return the note, or empty when there is none
   */
  public Optional<String> getSpecialInstructions() {
    return Optional.ofNullable(specialInstructions);
  }

  /**
   * Where the order came from (KAN-365).
   *
   * @return the channel and the staff member who took it, when one did
   */
  public OrderSource getSource() {
    return new OrderSource(
        channel,
        Optional.ofNullable(takenBy),
        Optional.ofNullable(deviceId),
        Optional.ofNullable(externalId)
            .map(id -> new OrderSource.ExternalOrder(id, externalNumber, externalDelivered)));
  }

  /**
   * When the order was placed.
   *
   * @return the time
   */
  public Instant getPlacedAt() {
    return placedAt;
  }

  /**
   * How it reached the backend when a till took it without a connection (KAN-382).
   *
   * @return its times and totals, or empty for every other order
   */
  public Optional<TakenOffline> getTakenOffline() {
    return Optional.ofNullable(takenOffline);
  }

  /**
   * The later time the customer asked for (KAN-298).
   *
   * @return the time, or empty for an order for as soon as possible
   */
  public Optional<Instant> getRequestedTime() {
    return Optional.ofNullable(requestedTime);
  }

  /**
   * When the kitchen starts an order for a later time (KAN-301).
   *
   * @return the time, or empty for an order for as soon as possible
   */
  public Optional<Instant> getKitchenAt() {
    return Optional.ofNullable(kitchenAt);
  }

  /**
   * How many times the abandoned-order sweep left this order for staff or a later check (KAN-258).
   *
   * @return the count
   */
  public int getSweepAttempts() {
    return sweepAttempts;
  }

  /**
   * When the abandoned-order sweep may check this order again, or empty when it is due now.
   *
   * @return the next check time
   */
  public Optional<Instant> getSweepNextCheckAt() {
    return Optional.ofNullable(sweepNextCheckAt);
  }

  /**
   * Defers the next abandoned-order check, so an order the sweep cannot close leaves the head of
   * the batch and newer orders are reached (KAN-258). An order the sweep left backs off
   * exponentially; one skipped only because its location's provider did not answer waits one base
   * delay, or longer if it already waits longer, and keeps its attempt count, since nothing is
   * wrong with the order itself.
   *
   * @param now the current time
   * @param baseDelay the first wait; each further attempt doubles it
   * @param maxDelay the longest wait
   * @param backoff whether this counts as an attempt and backs off
   * @return the attempt count after this deferral
   */
  public int deferSweepCheck(Instant now, Duration baseDelay, Duration maxDelay, boolean backoff) {
    if (!backoff) {
      // A skip never shortens a longer wait the order already has, so a stuck order that is
      // skipped stays out of the head of the batch.
      Instant oneDelay = now.plus(baseDelay);
      if (sweepNextCheckAt == null || oneDelay.isAfter(sweepNextCheckAt)) {
        sweepNextCheckAt = oneDelay;
      }
      return sweepAttempts;
    }
    sweepAttempts++;
    long multiplier = 1L << Math.min(sweepAttempts - 1, 20);
    Duration delay = baseDelay.multipliedBy(multiplier);
    if (delay.compareTo(maxDelay) > 0) {
      delay = maxDelay;
    }
    sweepNextCheckAt = now.plus(delay);
    return sweepAttempts;
  }

  /**
   * The lines, in order.
   *
   * @return the lines
   */
  public List<OrderLine> getLines() {
    return List.copyOf(lines);
  }

  /**
   * The version that {@code If-Match} checks.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * Moves the order to another status for staff or the system, following {@link OrderTransitions}.
   * The caller writes the status history entry and publishes the change. Handing over an order that
   * is paid in person records its payment too, since that is when the restaurant takes the cash
   * (KAN-403).
   *
   * @param to the status asked for
   * @return the status before
   * @throws DomainException with {@link OrderErrorCode#ORDER_STATUS_NOT_ALLOWED} if the move is not
   *     allowed from the current status, {@link OrderErrorCode#ORDER_NOT_PAID} if an online order
   *     whose payment has not arrived would move anywhere but cancelled (BR-023), or {@link
   *     OrderErrorCode#ORDER_CASH_NOT_RETURNED} if it would be cancelled while a till still holds
   *     cash for it (KAN-375)
   */
  public OrderStatus moveTo(OrderStatus to) {
    Objects.requireNonNull(to, "to");
    if (!OrderTransitions.allowed(fulfillment, status, to)) {
      throw new DomainException(
          OrderErrorCode.ORDER_STATUS_NOT_ALLOWED,
          "An order that is %s cannot become %s".formatted(describe(status), describe(to)));
    }
    if (to != OrderStatus.CANCELLED && awaitsOnlinePayment()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID,
          "This online order can only wait for its payment or be cancelled");
    }
    if (to == OrderStatus.CANCELLED && holdsTillPayment()) {
      throw new DomainException(
          OrderErrorCode.ORDER_CASH_NOT_RETURNED,
          "Give the money back at the till first, then cancel the order");
    }
    if (to != OrderStatus.CANCELLED
        && to != OrderStatus.CONFIRMED
        && to != OrderStatus.PREPARING
        && isHolding()) {
      throw new DomainException(
          OrderErrorCode.ORDER_COURSE_HELD,
          "The kitchen has not got every course yet. Send the rest or take it off first.");
    }
    OrderStatus from = status;
    status = to;
    if (isPaidAtHandover() && awaitsPayment()) {
      recordPaymentReceived();
    }
    return from;
  }

  /**
   * Takes back the order's last move, which was a mistake. A payment that the handover alone
   * recorded ({@link #isPaidByHandover}) is taken back with it; money that a till or a card took
   * stays.
   *
   * @param before the status it had before that move
   * @return the status it had until now
   * @throws DomainException with {@link OrderErrorCode#ORDER_STATUS_NOT_ALLOWED} when the move
   *     cannot be taken back
   */
  public OrderStatus undoTo(OrderStatus before) {
    if (!OrderTransitions.undoable(fulfillment, status, before)) {
      throw new DomainException(
          OrderErrorCode.ORDER_STATUS_NOT_ALLOWED,
          "An order that is %s cannot go back".formatted(describe(status)));
    }
    if (isPaidByHandover()) {
      paymentStatus = PaymentStatus.PENDING;
    }
    final OrderStatus from = status;
    status = before;
    return from;
  }

  /**
   * Whether nothing but the handover says that the order was paid: staff without a till gave it to
   * the guest, so they took the money too (KAN-403).
   *
   * @return true for an order handed over and paid that no till and no card took money for
   */
  public boolean isPaidByHandover() {
    return isPaidAtHandover()
        && paymentStatus == PaymentStatus.PAID
        && !paymentMethod.isTakenAtTill();
  }

  /**
   * Notes that the kitchen started the order, which may be earlier than planned (KAN-301).
   *
   * @param now when it started
   */
  public void startInKitchen(Instant now) {
    if (kitchenAt != null && now.isBefore(kitchenAt)) {
      kitchenAt = now;
    }
  }

  /**
   * Moves an order for a later time to another time (KAN-301). The caller checks that the location
   * offers it.
   *
   * @param schedule the new time
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_SCHEDULED} for an order for as
   *     soon as possible, {@link OrderErrorCode#ORDER_RESCHEDULE_TOO_LATE} once the kitchen started
   *     it or it was cancelled, or {@link OrderErrorCode#ORDER_NOT_PAID} while an online order
   *     waits for its payment (BR-023)
   */
  public void reschedule(NewOrder.Schedule schedule) {
    if (requestedTime == null) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_SCHEDULED, "The order is for as soon as possible");
    }
    if (status != OrderStatus.PENDING && status != OrderStatus.CONFIRMED) {
      throw new DomainException(
          OrderErrorCode.ORDER_RESCHEDULE_TOO_LATE,
          "The order is already %s".formatted(describe(status)));
    }
    if (awaitsOnlinePayment()) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID,
          "This online order can only wait for its payment or be cancelled");
    }
    requestedTime = schedule.requestedTime();
    kitchenAt = schedule.kitchenAt();
    cateringDate = schedule.cateringDate().orElse(null);
  }

  /**
   * The date a catering order is for at its location (KAN-304), which the daily limit counts by.
   *
   * @return the date, or empty for an everyday order
   */
  public Optional<LocalDate> getCateringDate() {
    return Optional.ofNullable(cateringDate);
  }

  /**
   * Whether the order is to be accepted now without staff (KAN-306): its location accepted orders
   * automatically when it was placed, nothing moved it since, and a card order's payment arrived
   * (BR-023).
   *
   * @return true when the system accepts it
   */
  public boolean isDueForAutoAccept() {
    return autoAccept
        && status == OrderStatus.PENDING
        && (paymentMethod != PaymentMethod.ONLINE || paymentStatus == PaymentStatus.PAID);
  }

  /**
   * Cancels the order for its customer, who may do so only before the kitchen starts.
   *
   * @return the status before
   * @throws DomainException with {@link OrderErrorCode#ORDER_CANCEL_TOO_LATE} once the order is
   *     being prepared or later
   */
  public OrderStatus cancelForCustomer() {
    if (!OrderTransitions.customerMayCancel(status)) {
      throw new DomainException(
          OrderErrorCode.ORDER_CANCEL_TOO_LATE,
          "The order is already %s; contact the restaurant to change it"
              .formatted(describe(status)));
    }
    return moveTo(OrderStatus.CANCELLED);
  }

  /**
   * Records that the order's payment arrived. A repeat for a paid order changes nothing, since
   * payment providers may report the same payment twice.
   *
   * @return true if the payment status changed
   * @throws DomainException with {@link OrderErrorCode#ORDER_ALREADY_REFUNDED} if the order was
   *     already refunded, which a new payment cannot undo
   */
  public boolean recordPaymentReceived() {
    return switch (paymentStatus) {
      case PAID -> false;
      case PENDING, FAILED -> {
        paymentStatus = PaymentStatus.PAID;
        yield true;
      }
      case PARTIALLY_REFUNDED, REFUNDED ->
          throw new DomainException(
              OrderErrorCode.ORDER_ALREADY_REFUNDED, "A refunded order cannot take a new payment");
    };
  }

  /**
   * Records at a till that the whole total was paid (KAN-375), and how, which replaces how the
   * order was to be paid. When it is earned as a sale does not change: loyalty points still wait
   * for the handover.
   *
   * @param method in cash, on the restaurant's own card machine or to a delivery service; {@link
   *     #payWithCustomTender} records the location's own ways to pay
   * @throws IllegalStateException if the order is not one that {@link #isPayableAtTill} allows
   * @throws IllegalArgumentException if nothing is paid that way at a till
   */
  public void payAtTill(PaymentMethod method) {
    if (!method.isTakenAtTill() || method == PaymentMethod.CUSTOM_TENDER) {
      throw new IllegalArgumentException("No till records %s".formatted(method));
    }
    paidAtTill(method);
  }

  /**
   * As {@link #payAtTill}, with one of the location's own ways to pay (KAN-461).
   *
   * @param tenderId which way to pay
   * @param name what it is called now
   * @throws IllegalStateException if the order is not one that {@link #isPayableAtTill} allows
   */
  public void payWithCustomTender(UUID tenderId, String name) {
    paidAtTill(PaymentMethod.CUSTOM_TENDER);
    customTenderId = Objects.requireNonNull(tenderId, "tenderId");
    customTenderName = Objects.requireNonNull(name, "name");
  }

  private void paidAtTill(PaymentMethod method) {
    if (!isPayableAtTill() || tillPaid.signum() > 0) {
      throw new IllegalStateException(
          "A %s %s order takes no whole payment at a till".formatted(paymentMethod, paymentStatus));
    }
    paymentMethod = method;
    paymentStatus = PaymentStatus.PAID;
    tillPaid = total;
  }

  /**
   * Records at a till that a part of the total was paid, or all that was left of it. The order is
   * paid once the parts come to the total.
   *
   * @param amount what was paid, with the tip
   * @param paidTip the tip in it, which the order's tip and total grow by
   * @throws IllegalStateException if the order is not one that {@link #isPayableAtTill} allows, or
   *     less is left
   */
  public void payPartAtTill(Money amount, Money paidTip) {
    Money due = getDue();
    if (!isPayableAtTill() || amount.minus(paidTip).isGreaterThan(due)) {
      throw new IllegalStateException(
          "A %s %s order takes no such payment at a till".formatted(paymentMethod, paymentStatus));
    }
    addTip(paidTip);
    settleAtTill(tillPaid.add(amount.amount()));
  }

  /**
   * Records a card that was charged at a till already (KAN-374). Staff may have changed the order
   * while the guest held the card to the reader, so it may be more than is left: the order then has
   * the rest to give back.
   *
   * @param amount what was charged, with the tip
   * @param paidTip the tip in it, which the order's tip and total grow by
   * @throws IllegalStateException if the order takes no changes of its payments
   */
  public void chargedAtTill(Money amount, Money paidTip) {
    if (!isSettledAtTillOnly()) {
      throw new IllegalStateException(
          "A %s %s order takes no card at a till".formatted(paymentMethod, paymentStatus));
    }
    BigDecimal held = heldAtTill();
    addTip(paidTip);
    settleAtTill(held.add(amount.amount()));
  }

  /**
   * Records at a till that a part of what was paid went back: because staff changed the order and
   * it comes to less, or because the guest pays that part another way after all.
   *
   * @param amount what went back, with the tip
   * @param tipBack the tip in it, which the order's tip and total shrink by
   * @throws IllegalStateException if that is more than the order has to give back
   */
  public void giveBackAtTill(Money amount, Money tipBack) {
    BigDecimal left = heldAtTill().subtract(amount.amount());
    boolean undoesPart = awaitsPayment();
    if (left.signum() < 0
        || (!undoesPart && amount.minus(tipBack).isGreaterThan(getGiveBack()))
        || !isSettledAtTillOnly()) {
      throw new IllegalStateException("A till can't give %s back".formatted(amount.amount()));
    }
    addTip(money(tipBack.amount().negate()));
    settleAtTill(left);
  }

  /**
   * Changes the tip that guests left on a card at a till. The order's total follows, and so does
   * what was paid.
   *
   * @param more how much more it is; negative for less
   * @throws IllegalStateException if the order takes no changes of its payments
   */
  public void changeTipAtTill(Money more) {
    BigDecimal held = heldAtTill();
    if (held.signum() == 0 || !isSettledAtTillOnly()) {
      throw new IllegalStateException("A till can't change the tip of this order");
    }
    addTip(more);
    settleAtTill(held.add(more.amount()));
  }

  /**
   * Notes how the order is paid now that its payments at tills changed.
   *
   * @param method one way that a till takes, {@link PaymentMethod#SPLIT} for several, or empty when
   *     nothing is paid any more
   * @param tenderId which of the location's own ways to pay, or {@code null}
   * @param tenderName what that is called, or {@code null}
   */
  public void paidWith(
      Optional<PaymentMethod> method, @Nullable UUID tenderId, @Nullable String tenderName) {
    if (method.filter(way -> !way.isTakenAtTill()).isPresent()
        || method.equals(Optional.of(PaymentMethod.CUSTOM_TENDER)) != (tenderId != null)) {
      throw new IllegalArgumentException("No till records %s".formatted(method));
    }
    paymentMethod =
        method.orElse(
            fulfillment == Fulfillment.DELIVERY
                ? PaymentMethod.CASH_ON_DELIVERY
                : PaymentMethod.CASH_ON_PICKUP);
    customTenderId = tenderId;
    customTenderName = tenderName;
  }

  private void addTip(Money more) {
    tip = tip.add(more.amount());
    total = total.add(more.amount());
  }

  /** Takes over what tills hold now, and whether that pays the order. */
  private void settleAtTill(BigDecimal held) {
    tillPaid = held;
    paymentStatus = held.compareTo(total) >= 0 ? PaymentStatus.PAID : PaymentStatus.PENDING;
  }

  /** What tills took for the order and did not give back, refunds aside. */
  private BigDecimal heldAtTill() {
    return awaitsPayment() || !paymentMethod.isTakenAtTill() ? tillPaid : tillPaid.max(total);
  }

  /**
   * What tills hold for an order that is not simply paid: the parts paid so far, or what was paid
   * before the order came to another total.
   *
   * @return the amount; zero before anything was paid
   */
  public Money getHeldAtTill() {
    return money(heldAtTill());
  }

  /**
   * What is still to be paid.
   *
   * @return the total less the parts that tills took; zero once it is paid
   */
  public Money getDue() {
    return money(awaitsPayment() ? total.subtract(tillPaid) : BigDecimal.ZERO.setScale(2));
  }

  /**
   * What the guest paid more than the order comes to since staff changed it.
   *
   * @return what still has to go back; zero for nothing
   */
  public Money getGiveBack() {
    return money(
        awaitsPayment() || tillPaid.compareTo(total) <= 0
            ? BigDecimal.ZERO.setScale(2)
            : tillPaid.subtract(total));
  }

  /**
   * Whether the payments that tills took for the order may still be changed: it was not cancelled
   * and nothing of it was refunded.
   *
   * @return true when they may
   */
  public boolean isSettledAtTillOnly() {
    return status != OrderStatus.CANCELLED
        && refundedAmount.signum() == 0
        && paymentMethod != PaymentMethod.ONLINE
        && paymentMethod != PaymentMethod.ELSEWHERE;
  }

  /**
   * Whether the order still waits to be paid at the restaurant, so a till may take its payment. An
   * online order is left out: its customer may be paying by card at the same moment. So is one that
   * is paid where it was made (KAN-435).
   *
   * @return true for an order that is not cancelled, not paid and not paid online or elsewhere,
   *     with something to pay
   */
  public boolean isPayableAtTill() {
    return paymentMethod != PaymentMethod.ONLINE
        && paymentMethod != PaymentMethod.ELSEWHERE
        && awaitsPayment()
        && status != OrderStatus.CANCELLED
        && total.signum() > 0;
  }

  /**
   * Records money given back, by the payment provider (KAN-118) or in cash at a till (KAN-375): the
   * amount, the units an item refund covered, and the payment status after it.
   *
   * @param amount what went back
   * @param units the units per line for an item refund; empty otherwise
   * @return whether the customer now has everything back: the settled refunds reach the order
   *     total, which is also what marks the order refunded rather than partly refunded
   * @throws IllegalStateException if the order was not paid by card or at a till, or the refund is
   *     more than is left
   * @throws IllegalArgumentException if a line is not on this order or has too few units left
   */
  public boolean recordRefund(Money amount, Map<UUID, Integer> units) {
    if (!holdsPayment()
        || !(paymentMethod == PaymentMethod.ONLINE || paymentMethod.isTakenAtTill())
        || getGiveBack().amount().signum() > 0) {
      throw new IllegalStateException(
          "Only an order paid by card or at a till can be refunded, not a %s %s"
              .formatted(paymentMethod, paymentStatus));
    }
    Money refunded = getRefundedAmount().plus(amount);
    if (refunded.isGreaterThan(getTotal())
        || !amount.isGreaterThan(Money.zero(amount.currency()))) {
      throw new IllegalStateException(
          "A refund of %s does not fit the order".formatted(amount.amount()));
    }
    units.forEach((lineId, count) ->
        lines.stream()
            .filter(line -> lineId.equals(line.getId()))
            .findFirst()
            .orElseThrow(
                () -> new IllegalArgumentException("Line %s is not on the order".formatted(lineId)))
            .refund(count));
    refundedAmount = refunded.amount();
    boolean paidBackInFull = refunded.equals(getTotal());
    paymentStatus = paidBackInFull ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
    return paidBackInFull;
  }

  /**
   * Counts money that the guest's bank took back after a lost dispute as refunded, and no more than
   * the order has left: what was refunded before counts once.
   *
   * @param amount what the bank took back
   * @return what the order counts of it, zero when it holds no money any more
   */
  public Money recordLostDispute(Money amount) {
    Money left = getTotal().minus(getRefundedAmount());
    Money counted = amount.isGreaterThan(left) ? left : amount;
    if (!holdsPayment() || counted.amount().signum() <= 0) {
      return Money.zero(amount.currency());
    }
    refundedAmount = getRefundedAmount().plus(counted).amount();
    paymentStatus =
        counted.equals(left) ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
    return counted;
  }

  /**
   * Whether the order was handed over and its customer paid in person when they got it.
   *
   * @return true for a picked up, delivered or served order that is not paid online or elsewhere
   */
  public boolean isPaidAtHandover() {
    return paymentMethod != PaymentMethod.ONLINE
        && paymentMethod != PaymentMethod.ELSEWHERE
        && isHandedOver();
  }

  private boolean isHandedOver() {
    return status == OrderStatus.PICKED_UP
        || status == OrderStatus.DELIVERED
        || status == OrderStatus.SERVED;
  }

  /**
   * Whether the restaurant holds money the customer paid online, all or part of it, so cancelling
   * the order gives that money back.
   *
   * @return true for a paid or partly refunded online order whose total was not zero
   */
  public boolean holdsCardPayment() {
    return paymentMethod == PaymentMethod.ONLINE && holdsPayment();
  }

  /**
   * Whether only a manager or an owner cancels the order: a card payment goes back to the customer,
   * and cash may have changed hands for an order taken at a till that nobody recorded (KAN-376).
   *
   * @return true for an order that holds a card payment or was taken on a paired till
   */
  public boolean isCancelledByManagers() {
    return holdsCardPayment() || deviceId != null;
  }

  /**
   * Whether the restaurant holds money that a till took for the order, all or part of it.
   *
   * @return true until all of it was given back
   */
  public boolean holdsTillPayment() {
    return paymentMethod.isTakenAtTill()
        && (holdsPayment()
            || (awaitsPayment() && tillPaid.signum() > 0)
            || getGiveBack().amount().signum() > 0);
  }

  private boolean holdsPayment() {
    return total.signum() > 0
        && (paymentStatus == PaymentStatus.PAID
            || paymentStatus == PaymentStatus.PARTIALLY_REFUNDED);
  }

  /**
   * What staff took off the order.
   *
   * @return the discount, or empty for none
   */
  public Optional<GivenDiscount> getStaffDiscount() {
    return Optional.ofNullable(staffDiscount);
  }

  /**
   * What the discount on all of the order takes off.
   *
   * @return the amount, zero for nothing
   */
  public Money getStaffDiscountAmount() {
    return money(staffDiscountAmount());
  }

  /**
   * Why the order has no sales tax (KAN-491).
   *
   * @return the exempt buyer, or empty for an order that is taxed
   */
  public Optional<TaxExemption> getTaxExemption() {
    return Optional.ofNullable(taxExemption);
  }

  /**
   * Takes the sales tax off, or charges it again. The caller prices the order again right after,
   * with {@link #repriceChanged}.
   *
   * @param exemption the exempt buyer, or {@code null} for none
   * @throws IllegalStateException if {@link #takesStaffDiscount} is false
   */
  public void exemptFromTax(@Nullable TaxExemption exemption) {
    requireTakesStaffDiscount();
    taxExemption = exemption;
  }

  /**
   * Whether staff may still take something off (KAN-376): they took the order themselves, nobody
   * paid for it yet, and it was neither cancelled nor handed over.
   *
   * @return true when they may
   */
  public boolean takesStaffDiscount() {
    return channel == OrderChannel.TILL
        && awaitsPayment()
        && status != OrderStatus.CANCELLED
        && !isPaidAtHandover();
  }

  /**
   * Whether the guest's points or a coupon may still come off (KAN-499): as for a staff discount,
   * and no till took a part of the money yet.
   *
   * @return true when they may
   */
  public boolean takesRewards() {
    return takesStaffDiscount() && tillPaid.signum() == 0;
  }

  /**
   * Whether staff may still change what is on the order: they took it themselves, and it was
   * neither cancelled, sent out nor handed over. The kitchen may be cooking it already. After a
   * till took money for it, the change leaves something to pay or to give back, which only a till
   * that knows of it can settle. A delivery service's order is changed there, and one that was
   * refunded stays.
   *
   * @param alsoPaid whether the caller settles the difference on an order that is paid, all or part
   * @return true when they may
   */
  public boolean isChangeableByStaff(boolean alsoPaid) {
    if (status == OrderStatus.OUT_FOR_DELIVERY) {
      return false;
    }
    if (tillPaid.signum() == 0 && takesStaffDiscount()) {
      return true;
    }
    return alsoPaid
        && channel == OrderChannel.TILL
        && isSettledAtTillOnly()
        && !paymentMethod.isDeliveryService()
        && !isHandedOver();
  }

  /**
   * Changes an order that staff took. The caller prices it again right after, with {@link
   * #repriceChanged}.
   *
   * @param change the order as it is to be
   * @param alsoPaid as for {@link #isChangeableByStaff}
   * @param now when
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_CHANGEABLE} if {@link
   *     #isChangeableByStaff} is false
   */
  public void changeByStaff(StaffChange change, boolean alsoPaid, Instant now) {
    requireChangeableByStaff(alsoPaid);
    replaceContent(change, now);
    if (!paymentMethod.isTakenAtTill()) {
      paymentMethod = PaymentMethod.onHandover(fulfillment);
    }
    if (fulfillment != Fulfillment.DELIVERY) {
      deliveryAddress = null;
      chargeDelivery(BigDecimal.ZERO);
    }
    // An order that is ready stays ready, under the word its new way out has for it.
    if (status == OrderStatus.READY || status == OrderStatus.READY_FOR_PICKUP) {
      status = fulfillment == Fulfillment.PICKUP ? OrderStatus.READY_FOR_PICKUP : OrderStatus.READY;
    }
  }

  /**
   * Sends an order that staff took to an address, or to another one (KAN-488). Its price is worked
   * out again after this.
   *
   * @param address where it goes
   * @param fee what delivering there costs
   * @throws IllegalStateException if it is no delivery that staff may still change
   */
  public void deliverByStaff(DeliveryAddress address, Money fee) {
    if (fulfillment != Fulfillment.DELIVERY || !isChangeableByStaff(true)) {
      throw new IllegalStateException("Only an open delivery that staff took gets an address");
    }
    deliveryAddress = Objects.requireNonNull(address, "address");
    chargeDelivery(fee.amount());
  }

  private void chargeDelivery(BigDecimal fee) {
    total = total.subtract(deliveryFee).add(fee);
    deliveryFee = fee;
  }

  /**
   * Whether the kitchen has the order, except for the courses that staff hold back: not an order
   * that nobody accepted, nor one for later that the kitchen starts another time.
   *
   * @param now the time
   * @return true when it does
   */
  public boolean isWithKitchen(Instant now) {
    return status != OrderStatus.PENDING
        && (status != OrderStatus.CONFIRMED || kitchenAt == null || !now.isBefore(kitchenAt));
  }

  /**
   * Refuses a change that {@link #isChangeableByStaff} does not allow.
   *
   * @param alsoPaid as there
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_CHANGEABLE}
   */
  public void requireChangeableByStaff(boolean alsoPaid) {
    if (!isChangeableByStaff(alsoPaid)) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_CHANGEABLE,
          tillPaid.signum() > 0 || !awaitsPayment()
              ? "This order is paid, and only an open one that staff took and nobody refunded can"
                  + " still be changed."
              : "Only an open order that staff took can be changed.");
    }
  }

  /**
   * Takes over an order from outside as it is there now (KAN-437), with the amounts charged there.
   *
   * @param change the order as it is to be
   * @param now when
   * @return whether the kitchen has something else to read; another name or label alone is not
   * @throws IllegalStateException if the order was made here, or is cancelled
   */
  public boolean changeExternally(ExternalChange change, Instant now) {
    if (!channel.isExternal() || status == OrderStatus.CANCELLED) {
      throw new IllegalStateException("Only an open order from outside is changed from there");
    }
    boolean different = differsFrom(change.content());
    if (different) {
      replaceContent(change.content(), now);
    } else {
      rename(change.content());
    }
    PricedOrder priced =
        new ChargedElsewhere(
                lines.stream().map(line -> line.priceLine(currency)).toList(),
                change.discount(),
                change.tax(),
                change.tip(),
                change.total())
            .priced();
    takeOver(priced);
    restaurantFee = priced.breakdown().restaurantFee().amount();
    tip = priced.breakdown().tip().amount();
    total = priced.breakdown().total().amount();
    settleElsewhere(change.paid());
    readUpTo(change.revision());
    return different;
  }

  /**
   * Notes whether an order from outside is paid there. Nothing here holds the money.
   *
   * @param paid whether it is
   */
  public void settleElsewhere(boolean paid) {
    paymentStatus = paid ? PaymentStatus.PAID : PaymentStatus.PENDING;
  }

  /**
   * Notes where the guest of an order from outside wants it. Nobody here is sent there: whoever
   * sold it has a driver, or staff read the address.
   *
   * @param address the address as that place writes it, or empty when it gives none
   * @param delivered whether a driver brings it
   * @throws IllegalStateException if the order was made here
   */
  public void goesTo(Optional<String> address, boolean delivered) {
    if (!channel.isExternal()) {
      throw new IllegalStateException("An order made here has its own delivery address");
    }
    externalAddress = address.orElse(null);
    externalDelivered = delivered;
  }

  /**
   * Where the guest of an order from outside wants it.
   *
   * @return the address as that place writes it, or empty
   */
  public Optional<String> getExternalAddress() {
    return Optional.ofNullable(externalAddress);
  }

  /**
   * Keeps what was sent of the guest of an order from outside, for tracing a name or a number that
   * reads wrong here (KAN-506).
   *
   * @param sent what was sent, or empty when it reads the same here
   */
  public void sentFor(Optional<String> sent) {
    externalGuest = sent.orElse(null);
  }

  /**
   * What was sent of the guest of an order from outside, where that reads otherwise here.
   *
   * @return the name, the phone number or both as they came, or empty when they read the same
   */
  public Optional<String> getSentFor() {
    return Optional.ofNullable(externalGuest);
  }

  /**
   * Notes how far a program had read an order from outside.
   *
   * @param revision the revision it sent
   */
  public void readUpTo(long revision) {
    externalRevision = revision;
  }

  /**
   * Whether a program sent the order as it was at a revision, or later.
   *
   * @param revision the revision
   * @return true when there is nothing new in it
   */
  public boolean isReadUpTo(long revision) {
    return externalRevision != null && externalRevision >= revision;
  }

  private boolean differsFrom(StaffChange change) {
    return !change.added().isEmpty()
        || lines.stream()
            .anyMatch(line ->
                Optional.ofNullable(change.kept().get(line.getId())).filter(line::is).isEmpty())
        || fulfillment != change.fulfillment()
        || !getSpecialInstructions().orElse("").equals(change.specialInstructions())
        || !getRequestedTime().equals(change.schedule().map(NewOrder.Schedule::requestedTime));
  }

  private void rename(StaffChange change) {
    seat(change.seating(), change.label());
    change
        .guest()
        .ifPresent(guest -> {
          guestName = guest.name().orElse(null);
          guestEmail = guest.email().orElse(null);
          guestPhone = guest.phone().orElse(null);
        });
  }

  private void replaceContent(StaffChange change, Instant now) {
    final boolean holding = isHolding();
    final String noteBefore = specialInstructions;
    final Fulfillment before = fulfillment;
    final Instant timeBefore = requestedTime;
    rename(change);
    fulfillment = change.fulfillment();
    specialInstructions =
        change.specialInstructions().isBlank() ? null : change.specialInstructions();
    requestedTime = change.schedule().map(NewOrder.Schedule::requestedTime).orElse(null);
    kitchenAt = change.schedule().map(NewOrder.Schedule::kitchenAt).orElse(null);
    int number =
        Stream.concat(lines.stream(), removedLines.stream())
            .mapToInt(OrderLine::getLineNumber)
            .max()
            .orElse(0);
    for (OrderLine line : List.copyOf(lines)) {
      StaffChange.KeptLine kept = change.kept().get(line.getId());
      if (kept == null) {
        line.remove(now);
        lines.remove(line);
        removedLines.add(line);
      } else {
        line.change(kept, now);
      }
    }
    lines.forEach(OrderLine::workOutStaffDiscount);
    for (NewOrderLine added : change.added()) {
      number++;
      lines.add(OrderLine.added(this, number, added, now));
    }
    boolean kitchenHears =
        Stream.concat(lines.stream(), removedLines.stream())
            .anyMatch(line -> !line.isHeld() && line.isChangedAt(now));
    // What changed about held dishes alone is no news to the kitchen: it has not got them.
    if (kitchenHears
        || !(holding || isHolding())
        || fulfillment != before
        || !Objects.equals(noteBefore, specialInstructions)
        || !Objects.equals(timeBefore, requestedTime)) {
      changedAt = now;
    }
  }

  /**
   * A new check beside this one, for guests who pay by themselves. It starts empty, where this one
   * is in the kitchen, and with none of its fees.
   *
   * @param number its number
   * @param source who opens it, and where
   * @return the check, not yet saved
   */
  public Order newCheck(String number, OrderSource source) {
    Order check = new Order();
    check.locationId = locationId;
    check.orderNumber = number;
    check.fulfillment = fulfillment;
    check.status = status;
    check.paymentMethod = paymentMethod;
    check.paymentStatus = PaymentStatus.PENDING;
    check.currency = currency;
    check.taxRate = taxRate;
    check.taxExemption = taxExemption;
    check.feePayer = feePayer;
    check.noDishpatchFeeReason = noDishpatchFeeReason;
    check.planId = planId;
    check.processingRate = processingRate;
    check.processingFixedFee = processingFixedFee;
    check.dishpatchFee = dishpatchFee;
    check.estimatedProcessingFee = estimatedProcessingFee;
    check.onlineOrderingFee = onlineOrderingFee;
    check.creditCardSurcharge = creditCardSurcharge;
    check.refundedAmount = zero();
    check.tillPaid = zero();
    check.comeToNothing();
    check.addedServiceCharge = addedServiceCharge;
    check.autoAccept = autoAccept;
    check.channel = source.channel();
    check.takenBy = source.takenBy().orElse(null);
    check.deviceId = source.device().orElse(null);
    // The kitchen makes its dishes in the turn they had.
    check.placedAt = placedAt;
    check.requestedTime = requestedTime;
    check.kitchenAt = kitchenAt;
    check.label = label;
    // Its dishes were ordered under these terms; what comes off them is worked out next.
    check.automaticDiscounts = automaticDiscounts;
    check.tableId = tableId;
    check.tableName = tableName;
    check.seatedAt = seatedAt;
    check.serverId = serverId;
    return check;
  }

  /**
   * Gives dishes to another check. The caller prices both again right after, with {@link
   * #repriceChanged}, or ends this one with {@link #joinedInto} when it has none left.
   *
   * @param target the other check
   * @param units how many of each line go, by the line's id
   * @return the dishes as they are on the other check, by the line they come from
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_JOINABLE} when the two are not of
   *     one kind
   */
  public Map<UUID, OrderLine> giveTo(Order target, Map<UUID, Integer> units) {
    if (getId().equals(target.getId())
        || !target.locationId.equals(locationId)
        || target.fulfillment != fulfillment
        || !target.currency.equals(currency)
        || target.taxRate.compareTo(taxRate) != 0
        || !target.isForSameBuyer(this)) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_JOINABLE,
          "Dishes go to another check of this location, to eat in or to go and taxed like this"
              + " one.");
    }
    int number =
        Stream.concat(target.lines.stream(), target.removedLines.stream())
            .mapToInt(OrderLine::getLineNumber)
            .max()
            .orElse(0);
    Map<UUID, OrderLine> given = new LinkedHashMap<>();
    for (OrderLine line : List.copyOf(lines)) {
      Integer count = units.get(line.getId());
      if (count == null) {
        continue;
      }
      number++;
      if (count < line.getQuantity()) {
        OrderLine part = line.split(count, target, number);
        target.lines.add(part);
        given.put(line.getId(), part);
      } else {
        lines.remove(line);
        line.moveTo(target, number);
        target.lines.add(line);
        given.put(line.getId(), line);
      }
    }
    return given;
  }

  /** Dishes never leave their tax behind: an exempt buyer's check gets none that are taxed. */
  private boolean isForSameBuyer(Order other) {
    return getTaxExemption()
        .map(TaxExemption::number)
        .equals(other.getTaxExemption().map(TaxExemption::number));
  }

  /**
   * Notes whose order it is when a till's guest shows a code that was sent to them (KAN-515). An
   * order that already says who it is for stays as it is.
   *
   * @param email the guest's address
   */
  public void isFor(String email) {
    if (customerId == null && guestEmail == null) {
      guestEmail = Objects.requireNonNull(email, "email");
    }
  }

  /**
   * Ends a check whose dishes are all on another one now. Nobody has to pay it any more, and it
   * counts for nothing.
   *
   * @param target the check that has its dishes and its guests
   * @return the status it had
   */
  public OrderStatus joinedInto(Order target) {
    if (!lines.isEmpty()) {
      throw new IllegalStateException("The check still has dishes");
    }
    if (guests != null && target.guests != null) {
      target.guests = Math.min(target.guests + guests, Seating.GUESTS_MAX);
    }
    final OrderStatus from = status;
    status = OrderStatus.CANCELLED;
    joinedIntoId = target.getId();
    addedServiceCharge = AddedServiceCharge.NONE;
    comeToNothing();
    return from;
  }

  /**
   * The check that has this one's dishes, since staff put the two together.
   *
   * @return the order id, or empty
   */
  public Optional<UUID> getJoinedInto() {
    return Optional.ofNullable(joinedIntoId);
  }

  private void comeToNothing() {
    subtotal = zero();
    discount = zero();
    lineDiscounts = zero();
    automaticDiscounts = null;
    tax = zero();
    restaurantFee = zero();
    deliveryFee = zero();
    tip = zero();
    serviceCharge = zero();
    total = zero();
  }

  private static BigDecimal zero() {
    return BigDecimal.ZERO.setScale(2);
  }

  /**
   * When staff last changed the order.
   *
   * @return the time, or empty when nobody did since it was placed
   */
  public Optional<Instant> getChangedAt() {
    return Optional.ofNullable(changedAt);
  }

  /**
   * When the program that brings orders to the kitchen confirmed that the order is there (KAN-462).
   *
   * @return the time, or empty when it did not since staff last changed the order
   */
  public Optional<Instant> getKitchenReceivedAt() {
    return Optional.ofNullable(kitchenReceivedAt)
        .filter(at -> changedAt == null || !at.isBefore(changedAt));
  }

  /**
   * The lines staff took off in the order's last change that the kitchen had.
   *
   * @return the lines, as they were
   */
  public List<OrderLine> getLinesRemovedLast() {
    return changedAt == null
        ? List.of()
        : removedLines.stream()
            .filter(line -> !line.isHeld() && line.isChangedAt(changedAt))
            .toList();
  }

  /**
   * The food and drink before any discount.
   *
   * @return the amount
   */
  public Money getLinesTotal() {
    return money(
        lines.stream().map(OrderLine::getLineTotal).reduce(BigDecimal.ZERO, BigDecimal::add));
  }

  /**
   * The food and drink less what a coupon and loyalty took off, which staff may take off.
   *
   * @return the amount
   */
  public Money getDiscountable() {
    return afterLineDiscounts().minus(otherDiscounts());
  }

  /**
   * The food and drink less what came off the dishes, by staff and by itself.
   *
   * @return the amount
   */
  public Money afterLineDiscounts() {
    return getLinesTotal().minus(getLineDiscounts()).minus(getAutomaticDiscount());
  }

  /**
   * The discounts that came off by themselves (KAN-519), as parts of the order's discount.
   *
   * @return each with its amount and its terms of then, the largest first; empty for none
   */
  public List<AppliedDiscounts.Applied> getAutomaticDiscounts() {
    return automaticDiscounts == null ? List.of() : automaticDiscounts;
  }

  /**
   * What they come to.
   *
   * @return the sum, zero for nothing
   */
  public Money getAutomaticDiscount() {
    return money(
        lines.stream()
            .map(OrderLine::getAutomaticDiscount)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
  }

  /**
   * Takes over what comes off by itself, in place of what did before. The caller prices the order
   * again right after, with {@link #repriceChanged}.
   *
   * @param applied the discounts and what each line gets, or {@link AppliedDiscounts#NONE}
   */
  public void useAutomatic(AppliedDiscounts applied) {
    automaticDiscounts = applied.discounts().isEmpty() ? null : applied.discounts();
    for (int i = 0; i < lines.size(); i++) {
      AppliedDiscounts.LineOff off =
          applied.lines().isEmpty()
              ? new AppliedDiscounts.LineOff(money(BigDecimal.ZERO), 0, null)
              : applied.lines().get(i);
      lines.get(i).useAutomatic(off.amount().amount(), off.units(), off.name());
    }
  }

  /**
   * What a coupon and points or a reward take off an order that staff took (KAN-499).
   *
   * @return both parts, {@link UsedRewards#NONE} for nothing
   */
  public UsedRewards getUsedRewards() {
    return usedRewards == null ? UsedRewards.NONE : usedRewards;
  }

  /**
   * Takes over what a coupon and points or a reward take off. The caller prices the order again
   * right after, with {@link #repriceChanged}.
   *
   * @param coupon the coupon, or {@code null} for none
   * @param used both parts
   * @throws IllegalStateException if the order is not from a till
   */
  public void useRewards(NewOrder.@Nullable AppliedCoupon coupon, UsedRewards used) {
    if (channel != OrderChannel.TILL) {
      throw new IllegalStateException("Only an order from a till changes what it uses");
    }
    couponId = coupon == null ? null : coupon.couponId();
    couponCode = coupon == null ? null : coupon.code();
    usedRewards = used.any() ? used : null;
  }

  /** What the coupon and loyalty took off, which is at most what the dishes still cost. */
  private Money otherDiscounts() {
    Money others =
        money(
            channel == OrderChannel.TILL
                ? getUsedRewards().total()
                : discount
                    .subtract(staffDiscountAmount())
                    .subtract(lineDiscounts)
                    .subtract(getAutomaticDiscount().amount()));
    Money left = afterLineDiscounts();
    return others.isGreaterThan(left) ? left : others;
  }

  /**
   * What staff took off single lines (KAN-490), as the lines are now.
   *
   * @return the sum, zero for nothing
   */
  public Money getLineDiscounts() {
    return money(
        lines.stream()
            .map(OrderLine::staffDiscountAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
  }

  /**
   * All that staff took off, as the order was last priced: off the whole of it and off single
   * lines.
   *
   * @return the sum, zero for nothing
   */
  public Money getGivenByStaff() {
    return money(staffDiscountAmount().add(lineDiscounts));
  }

  /**
   * Takes something off one line, in place of what came off it before. The caller prices the order
   * again right after, with {@link #repriceChanged}.
   *
   * @param lineId the line
   * @param given the discount, or {@code null} to take it back
   * @throws IllegalStateException if {@link #takesStaffDiscount} is false
   * @throws IllegalArgumentException if the order has no such line
   */
  public void discountLine(UUID lineId, @Nullable GivenLineDiscount given) {
    requireTakesStaffDiscount();
    lines.stream()
        .filter(line -> line.getId().equals(lineId))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("No such line"))
        .discount(given);
  }

  /**
   * Keeps what comes off the lines together to some amount, from the last line to the first.
   *
   * @param most how much may come off
   * @return what each line that was kept to less would have come to, by its id
   */
  public Map<UUID, Money> keepLineDiscountsTo(Money most) {
    BigDecimal over = getLineDiscounts().minus(most).amount();
    Map<UUID, Money> wanted = new LinkedHashMap<>();
    for (OrderLine line : lines.reversed()) {
      BigDecimal off = line.staffDiscountAmount();
      BigDecimal less = over.min(off);
      if (less.signum() > 0) {
        wanted.put(line.getId(), money(off));
        line.limitStaffDiscount(off.subtract(less));
        over = over.subtract(less);
      }
    }
    return wanted;
  }

  /**
   * What the order is priced from with another staff discount.
   *
   * @param off what staff take off; zero for nothing
   * @return the request for the pricing rules, with the prices and rates of when it was placed
   */
  public PricingRequest repricedWith(Money off) {
    return new PricingRequest(
        lines.stream().map(line -> line.priceLine(currency)).toList(),
        fulfillment,
        new LocationCharges(
            taxExemption == null ? taxRate : BigDecimal.ZERO,
            money(restaurantFee),
            fulfillment == Fulfillment.DELIVERY,
            money(deliveryFee)),
        otherDiscounts().plus(off),
        money(tip),
        addedServiceCharge.charge());
  }

  /**
   * Takes over a new staff discount and the price it leads to. The fees stay as they are: an order
   * that staff take has none that depend on its price (KAN-378 is open).
   *
   * @param given the discount
   * @param priced the price of {@link #repricedWith}
   * @throws IllegalStateException if {@link #takesStaffDiscount} is false
   */
  public void discountByStaff(GivenDiscount given, PricedOrder priced) {
    requireTakesStaffDiscount();
    reprice(priced);
    staffDiscount = given;
  }

  /**
   * Takes the staff discount back.
   *
   * @param priced the price of {@link #repricedWith} nothing off
   * @throws IllegalStateException if {@link #takesStaffDiscount} is false
   */
  public void removeStaffDiscount(PricedOrder priced) {
    requireTakesStaffDiscount();
    reprice(priced);
    staffDiscount = null;
  }

  /**
   * Takes over the price of the order after {@link #changeByStaff}, also of one that is paid.
   *
   * @param given the staff discount it has now, or {@code null} for none
   * @param priced the price of {@link #repricedWith} that discount
   */
  public void repriceChanged(@Nullable GivenDiscount given, PricedOrder priced) {
    reprice(priced);
    staffDiscount = given;
  }

  private void requireTakesStaffDiscount() {
    if (!takesStaffDiscount()) {
      throw new IllegalStateException("This order takes no staff discount");
    }
  }

  private void reprice(PricedOrder priced) {
    BigDecimal held = heldAtTill();
    PriceBreakdown breakdown = priced.breakdown();
    total = total.subtract(getBreakdown().total().amount()).add(breakdown.total().amount());
    takeOver(priced);
    if (held.signum() > 0) {
      settleAtTill(held);
    }
  }

  /** Takes over the food, what is off it and its tax, with each line's share. */
  private void takeOver(PricedOrder priced) {
    PriceBreakdown breakdown = priced.breakdown();
    subtotal = breakdown.subtotal().amount();
    discount = breakdown.discount().amount();
    lineDiscounts = getLineDiscounts().amount();
    tax = breakdown.tax().amount();
    // The guests need another bill.
    billedAt = null;
    serviceCharge = breakdown.serviceCharge().amount();
    for (int i = 0; i < lines.size(); i++) {
      lines.get(i).share(priced.lines().get(i));
    }
  }

  private BigDecimal staffDiscountAmount() {
    return staffDiscount == null ? BigDecimal.ZERO : staffDiscount.amount();
  }

  /**
   * Tells the module that this order was saved. Spring Data publishes it on every save, so no
   * caller can forget to (KAN-186).
   *
   * @return the event
   */
  @DomainEvents
  Collection<Object> saved() {
    return List.of(new OrderSaved(locationId, placedAt));
  }

  /** Whether this is an online order whose money has not arrived (BR-023). */
  private boolean awaitsOnlinePayment() {
    return paymentMethod == PaymentMethod.ONLINE && awaitsPayment();
  }

  private boolean awaitsPayment() {
    return paymentStatus == PaymentStatus.PENDING || paymentStatus == PaymentStatus.FAILED;
  }

  /** A status as words for messages, such as {@code out for delivery}. */
  private static String describe(OrderStatus status) {
    return status.name().toLowerCase(Locale.ROOT).replace('_', ' ');
  }

  /**
   * An amount in the order's currency.
   *
   * @param amount the stored amount
   * @return the money
   */
  private Money money(BigDecimal amount) {
    return new Money(amount, currency);
  }
}
