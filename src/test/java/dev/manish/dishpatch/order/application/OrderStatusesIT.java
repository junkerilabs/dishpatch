package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.coupon.domain.CouponOffer;
import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import dev.manish.dishpatch.coupon.infrastructure.CouponRedemptionRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.application.OrderStatuses.Why;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.BackgroundTasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** Order status changes against the real database: history, events, scope and races. */
@SpringBootTest
@RecordApplicationEvents
@Import(PostgresContainerConfiguration.class)
class OrderStatusesIT {

  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";
  private static final List<String> TABLES =
      Stream.of(
              List.of(
                  "coupon_redemptions",
                  "order_status_history",
                  "order_item_modifiers",
                  "order_items",
                  "guest_order_links",
                  "orders",
                  "coupons"),
              OrderMenu.TABLES,
              List.of("user_roles", "users", "sales_days", "locations"))
          .flatMap(List::stream)
          .toList();

  @Autowired private OrderStatuses statuses;
  @Autowired private PayableOrders payable;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private OrderRepository orders;
  @Autowired private CouponRepository coupons;
  @Autowired private CouponRedemptionRepository redemptions;
  @Autowired private OrderStatusChangeRepository history;
  @Autowired private LocationRepository locations;
  @Autowired private UserRepository users;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private ApplicationEvents events;

  private JdbcClient jdbc;
  private UUID couponId;
  private TwoTenants tenants;
  private UUID locationId;
  private UUID customerId;
  private OrderMenu menu;
  private StaffMember staff;
  private StaffMember owner;

  @BeforeEach
  void createLocationAndCustomer() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "sts-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    couponId = OrderFixtures.saveCoupon(jdbc, tenants.owner().getId());
    inOwner(() -> {
      locationId = locations.save(location()).getId();
      menu = OrderMenu.save(categories, items, groups);
      customerId = users.save(new User(TestData.email(), HASH, "Ana", Role.CUSTOMER)).getId();
      // Status history names who made each change, and its foreign key needs real users.
      staff =
          StaffMember.at(
              users.save(new User(TestData.email(), HASH, "Sam", Role.STAFF)).getId(),
              Set.of(locationId));
      owner =
          StaffMember.owner(
              users.save(new User(TestData.email(), HASH, "Olu", Role.OWNER)).getId());
      return null;
    });
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    BackgroundTasks.finish(jdbc, ids);
    for (String table : TABLES) {
      schemaOwner
          .jdbc()
          .sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    schemaOwner.jdbc().sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void staffChange_writesHistoryPublishesTheChangeAndBumpsTheVersion() {
    UUID id = cashDelivery("MS-1");

    Order changed =
        inOwner(() ->
            statuses.changeByStaff(
                id, OrderStatus.CONFIRMED, version(0), new Why("", Optional.empty()), staff));

    assertThat(changed.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    assertThat(changed.getVersion()).isEqualTo(1);
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .singleElement()
        .satisfies(change -> {
          assertThat(change.getFromStatus()).contains(OrderStatus.PENDING);
          assertThat(change.getToStatus()).isEqualTo(OrderStatus.CONFIRMED);
          assertThat(change.getChangedBy()).contains(staff.userId());
        });
    assertThat(events.stream(OrderStatusChanged.class))
        .singleElement()
        .satisfies(event -> {
          assertThat(event.orderId()).isEqualTo(id);
          assertThat(event.locationId()).isEqualTo(locationId);
          assertThat(event.from()).isEqualTo(OrderStatus.PENDING);
          assertThat(event.to()).isEqualTo(OrderStatus.CONFIRMED);
        });
  }

  @Test
  void staffAtAnotherLocation_seesNoOrder_whileTheOwnerDoes() {
    UUID id = cashDelivery("MS-1");
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    assertCode(
        () ->
            inOwner(() ->
                statuses.changeByStaff(
                    id,
                    OrderStatus.CONFIRMED,
                    version(0),
                    new Why("", Optional.empty()),
                    elsewhere)),
        OrderErrorCode.ORDER_NOT_FOUND);
    assertThat(
            inOwner(() ->
                    statuses.changeByStaff(
                        id,
                        OrderStatus.CONFIRMED,
                        version(0),
                        new Why("", Optional.empty()),
                        owner))
                .getStatus())
        .isEqualTo(OrderStatus.CONFIRMED);
  }

  @Test
  void otherTenant_cannotChangeTheOrder() {
    UUID id = cashDelivery("MS-1");

    assertCode(
        () ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(status ->
                        statuses.changeByStaff(
                            id,
                            OrderStatus.CONFIRMED,
                            version(0),
                            new Why("", Optional.empty()),
                            StaffMember.owner(UUID.randomUUID())))),
        OrderErrorCode.ORDER_NOT_FOUND);
  }

  @Test
  void staleIfMatch_isRefusedAndChangesNothing() {
    UUID id = cashDelivery("MS-1");
    inOwner(() ->
        statuses.changeByStaff(
            id, OrderStatus.CONFIRMED, version(0), new Why("", Optional.empty()), staff));

    assertCode(
        () ->
            inOwner(() ->
                statuses.changeByStaff(
                    id, OrderStatus.PREPARING, version(0), new Why("", Optional.empty()), staff)),
        PlatformErrorCode.PRECONDITION_FAILED);
    assertThat(inOwner(() -> orders.findById(id).orElseThrow().getStatus()))
        .isEqualTo(OrderStatus.CONFIRMED);
  }

  @Test
  void twoChangesFromTheSameVersion_onlyOneWins() throws Exception {
    UUID id = cashDelivery("MS-1");
    finishSalesDay();
    CountDownLatch firstWritten = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);

    final CompletableFuture<Order> first =
        CompletableFuture.supplyAsync(() ->
            inOwner(() -> {
              Order order =
                  statuses.changeByStaff(
                      id, OrderStatus.CONFIRMED, version(0), new Why("", Optional.empty()), staff);
              firstWritten.countDown();
              await(release);
              return order;
            }));
    assertThat(firstWritten.await(10, TimeUnit.SECONDS)).isTrue();
    final CompletableFuture<Order> second =
        CompletableFuture.supplyAsync(() ->
            inOwner(() ->
                statuses.changeByStaff(
                    id, OrderStatus.PREPARING, version(0), new Why("", Optional.empty()), staff)));
    waitUntilBlocked();
    release.countDown();

    assertThat(first.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    assertThatThrownBy(() -> second.get(10, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCauseInstanceOf(OptimisticLockingFailureException.class);
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .hasSize(1);
  }

  @Test
  void customer_cancelsTheirOwnOrderOnly() {
    UUID mine = cashDelivery("MS-1");
    UUID guest =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId,
                            menu.burgerId(),
                            menu.colaId(),
                            menu.cheeseId(),
                            "MS-2",
                            couponId)))
                .getId());

    assertCode(
        () ->
            inOwner(() ->
                statuses.cancelByCustomer(mine, UUID.randomUUID(), version(0), "changed mind")),
        OrderErrorCode.ORDER_NOT_FOUND);
    assertCode(
        () -> inOwner(() -> statuses.cancelByCustomer(guest, customerId, version(0), "")),
        OrderErrorCode.ORDER_NOT_FOUND);

    Order cancelled =
        inOwner(() -> statuses.cancelByCustomer(mine, customerId, version(0), " changed mind "));
    assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(mine, Limit.of(10))))
        .singleElement()
        .satisfies(change -> assertThat(change.getReason()).contains("changed mind"));
  }

  /** Cancelling gives the coupon use back unless a refund still has to (BR-014, KAN-333). */
  @Test
  void couponUse_followsTheOrder_andWaitsForTheRefundOfPaidOne() {
    UUID byCustomer = cashDelivery("MS-1");
    UUID unpaid = cardPickup("MS-2", false);
    UUID paid = cardPickup("MS-3", false);
    for (UUID order : List.of(byCustomer, unpaid, paid)) {
      inOwner(() ->
          redemptions.save(
              CouponRedemption.reserve(
                  couponId,
                  order,
                  customerId,
                  Money.of("2.00", "USD"),
                  CouponOffer.of(coupons.findById(couponId).orElseThrow()))));
    }

    inOwner(() -> statuses.cancelByCustomer(byCustomer, customerId, version(0), "Changed plans"));
    inOwner(() ->
        statuses.changeByStaff(
            unpaid,
            OrderStatus.CANCELLED,
            version(0),
            new Why("Never paid", Optional.empty()),
            staff));
    inOwner(() -> statuses.recordPaymentReceived(paid));
    assertThat(couponUse(paid)).isEqualTo("USED");
    inOwner(() -> statuses.changeBySystem(paid, OrderStatus.CANCELLED, "Closed early"));

    assertThat(couponUse(byCustomer)).isEqualTo("RELEASED");
    assertThat(couponUse(unpaid)).isEqualTo("RELEASED");
    assertThat(couponUse(paid)).isEqualTo("USED");
  }

  private String couponUse(UUID orderId) {
    return jdbc.sql("select status from coupon_redemptions where order_id = ?")
        .param(orderId)
        .query(String.class)
        .single();
  }

  @Test
  void systemChange_runsOnlyInsideTheCallersTransaction() {
    UUID id = cashDelivery("MS-1");

    assertThatThrownBy(() ->
            TwoTenants.as(
                tenants.owner(),
                () -> statuses.changeBySystem(id, OrderStatus.CANCELLED, "abandoned")))
        .isInstanceOf(IllegalTransactionStateException.class);

    inOwner(() -> statuses.changeBySystem(id, OrderStatus.CANCELLED, "abandoned"));
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .singleElement()
        .satisfies(change -> {
          assertThat(change.getChangedBy()).isEmpty();
          assertThat(change.getReason()).contains("abandoned");
        });
  }

  @Test
  void onlineOrder_waitsForItsPaymentBeforeTheKitchen() {
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId,
                            menu.burgerId(),
                            menu.colaId(),
                            menu.cheeseId(),
                            "MS-3",
                            couponId)))
                .getId());

    assertCode(
        () ->
            inOwner(() ->
                statuses.changeByStaff(
                    id, OrderStatus.CONFIRMED, version(0), new Why("", Optional.empty()), staff)),
        OrderErrorCode.ORDER_NOT_PAID);

    Order paid = inOwner(() -> statuses.recordPaymentReceived(id));
    inOwner(() -> statuses.recordPaymentReceived(id));
    assertThat(paid.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(events.stream(OrderPaid.class))
        .singleElement()
        .isEqualTo(new OrderPaid(id, locationId));
    assertThat(
            inOwner(() ->
                    statuses.changeByStaff(
                        id,
                        OrderStatus.CONFIRMED,
                        version(paid.getVersion()),
                        new Why("", Optional.empty()),
                        staff))
                .getStatus())
        .isEqualTo(OrderStatus.CONFIRMED);
  }

  @Test
  void latePayment_forCancelledOrder_isRecordedButSendsNoConfirmation() {
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId,
                            menu.burgerId(),
                            menu.colaId(),
                            menu.cheeseId(),
                            "MS-4",
                            couponId)))
                .getId());
    inOwner(() ->
        statuses.changeByStaff(
            id, OrderStatus.CANCELLED, version(0), new Why("", Optional.empty()), staff));

    Order paid = inOwner(() -> statuses.recordPaymentReceived(id));

    assertThat(paid.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    assertThat(paid.getPaymentStatus()).isEqualTo(PaymentStatus.PAID);
    assertThat(events.stream(OrderPaid.class)).isEmpty();
  }

  @Test
  void autoAccept_paidOrder_isAcceptedOnceByTheSystem_whateverTheRepeats() {
    UUID id = cardPickup("MS-5", true);

    inOwner(() -> statuses.recordPaymentReceived(id));
    inOwner(() -> statuses.recordPaymentReceived(id));

    assertThat(status(id)).isEqualTo(OrderStatus.CONFIRMED);
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .singleElement()
        .satisfies(change -> {
          assertThat(change.getFromStatus()).contains(OrderStatus.PENDING);
          assertThat(change.getToStatus()).isEqualTo(OrderStatus.CONFIRMED);
          assertThat(change.getChangedBy()).isEmpty();
          assertThat(change.getReason()).contains(OrderStatuses.ACCEPTED_AUTOMATICALLY);
        });
    assertThat(events.stream(OrderStatusChanged.class)).hasSize(1);
  }

  @Test
  void autoAccept_leavesUnpaidOrders_andOrdersPlacedWithoutIt() {
    UUID unpaid = cardPickup("MS-6", true);
    UUID leftToStaff = cardPickup("MS-7", false);

    inOwner(() -> {
      statuses.acceptAutomatically(unpaid);
      return statuses.recordPaymentReceived(leftToStaff);
    });

    assertThat(status(unpaid)).isEqualTo(OrderStatus.PENDING);
    assertThat(status(leftToStaff)).isEqualTo(OrderStatus.PENDING);
    assertThat(events.stream(OrderStatusChanged.class)).isEmpty();
  }

  @Test
  void autoAccept_leavesAnOrderTheAbandonedOrderJobRecovered_goingStraightToPreparing() {
    UUID id = cardPickup("MS-8", true);

    // The job records the payment and starts the order in one transaction (KAN-108).
    boolean started =
        inOwner(() -> {
          statuses.recordPaymentReceived(id);
          return payable.startPreparingPaid(id, "recovered");
        });

    assertThat(started).isTrue();
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .singleElement()
        .satisfies(change -> {
          assertThat(change.getFromStatus()).contains(OrderStatus.PENDING);
          assertThat(change.getToStatus()).isEqualTo(OrderStatus.PREPARING);
        });
  }

  @Test
  void autoAccept_neverOverwritesCancelMadeAtTheSameMoment() throws Exception {
    UUID id = cardPickup("MS-9", true);
    finishSalesDay();
    CountDownLatch cancelWritten = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);

    final CompletableFuture<Order> cancel =
        CompletableFuture.supplyAsync(() ->
            inOwner(() -> {
              Order order =
                  statuses.changeByStaff(
                      id, OrderStatus.CANCELLED, version(0), new Why("", Optional.empty()), staff);
              cancelWritten.countDown();
              await(release);
              return order;
            }));
    assertThat(cancelWritten.await(10, TimeUnit.SECONDS)).isTrue();
    final CompletableFuture<Order> payment =
        CompletableFuture.supplyAsync(() -> inOwner(() -> statuses.recordPaymentReceived(id)));
    waitUntilBlocked();
    release.countDown();

    assertThat(cancel.get(10, TimeUnit.SECONDS).getStatus()).isEqualTo(OrderStatus.CANCELLED);
    assertThatThrownBy(() -> payment.get(10, TimeUnit.SECONDS))
        .isInstanceOf(ExecutionException.class)
        .hasCauseInstanceOf(OptimisticLockingFailureException.class);
    // The provider's report is retried and finds the order cancelled.
    inOwner(() -> statuses.recordPaymentReceived(id));
    assertThat(status(id)).isEqualTo(OrderStatus.CANCELLED);
  }

  private OrderStatus status(UUID id) {
    return inOwner(() -> orders.findById(id).orElseThrow().getStatus());
  }

  private UUID cardPickup(String number, boolean autoAccept) {
    return inOwner(() -> {
      NewOrder order =
          OrderFixtures.customerPickupPaidOnline(locationId, customerId, menu.colaId(), number);
      return orders
          .save(Order.place(autoAccept ? OrderFixtures.autoAccepted(order) : order))
          .getId();
    });
  }

  private UUID cashDelivery(String number) {
    return inOwner(() -> {
      Order order =
          orders.save(
              Order.place(
                  OrderFixtures.customerDelivery(locationId, customerId, menu.colaId(), number)));
      return order.getId();
    });
  }

  private static IfMatch version(long version) {
    return IfMatch.require("\"%d\"".formatted(version));
  }

  /**
   * Gets the task that adds up the new order's day (KAN-186) out of the way. It would wait for the
   * first change too, on the last connection of a small pool, and leave none to look for the
   * second.
   */
  private void finishSalesDay() {
    BackgroundTasks.finish(jdbc, List.of(tenants.owner().getId()));
  }

  /** Waits until the second change is blocked on the first one's row lock. */
  private void waitUntilBlocked() throws InterruptedException {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    // A row lock wait shows on the waiting session, not as a lock on the table, so look for a
    // session of this database blocked on a statement that touches the orders table.
    while (jdbc.sql(
                """
                select count(*) from pg_stat_activity
                where wait_event_type = 'Lock' and datname = current_database()
                  and query ilike '%orders%'\
                """)
            .query(Long.class)
            .single()
        == 0) {
      assertThat(Instant.now()).isBefore(deadline);
      Thread.sleep(20);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(interrupted);
    }
  }

  private static void assertCode(Runnable attempt, ErrorCode code) {
    assertThatThrownBy(attempt::run)
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }

  private static Location location() {
    return new Location(
        "main-street",
        "Main Street",
        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        "MS-");
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}
