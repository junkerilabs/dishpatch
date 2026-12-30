package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.application.Checkout.PlaceOrder;
import dev.manish.dishpatch.order.application.Checkout.Placed;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestPaymentAccounts;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checkout against the real schema (KAN-193): the order, its lines, its first status and its coupon
 * use are written together with price snapshots; a retry with the same key places nothing new; and
 * concurrent orders against one coupon place no more orders than it has uses, the rest rolling back
 * whole. Retries sent at the same moment with one key also place one order, and another tenant
 * cannot order from this tenant's location.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@RecordApplicationEvents
class CheckoutIT {

  private static final List<String> TABLES =
      Stream.of(
              List.of(
                  "idempotency_keys",
                  "coupon_redemptions",
                  "order_status_history",
                  "order_item_modifiers",
                  "order_items",
                  "orders",
                  "order_number_sequences",
                  "coupon_scopes",
                  "coupons",
                  "menu_revisions"),
              OrderMenu.TABLES,
              List.of("payment_accounts", "location_hours", "locations"))
          .flatMap(List::stream)
          .toList();

  @Autowired private Checkout checkout;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private ApplicationEvents events;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID locationId;
  private OrderMenu menu;

  @BeforeEach
  void createLocationAndMenu() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "chk-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    inOwner(() -> {
      locationId = locations.save(openLocation()).getId();
      menu = OrderMenu.save(categories, items, groups);
      return null;
    });
    TestPaymentAccounts.connect(jdbc, tenants.owner().getId(), locationId);
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : TABLES) {
      schemaOwner
          .jdbc()
          .sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    // The tenants stay: the audit log the location changes wrote is append-only.
  }

  @Test
  void guestOrder_isWrittenOnce_withSnapshotsHistoryAndCouponUse() {
    String code = coupon(null);

    OrderCustomer guest = guest();
    String key = TestData.hex(16);
    Placed placed = inOwner(() -> checkout.place(order(code), guest, OrderSource.WEBSITE, key));
    Placed again = inOwner(() -> checkout.place(order(code), guest, OrderSource.WEBSITE, key));

    UUID orderId = placed.detail().order().id();
    assertThat(again.replayed()).isTrue();
    assertThat(again.detail().order().id()).isEqualTo(orderId);
    assertThat(count("orders")).isOne();
    // Two burgers at 9.50 and a cola at 2.50 make 21.50; the coupon takes 2.00; tax is 8% of
    // 19.50, 1.56; the restaurant's service fee is 1.00; the tip is 3.00; that is 25.06, and the
    // customer pays the $1.00 Dishpatch fee on top (option 2, KAN-230), so the total is 26.06.
    assertThat(
            jdbc.sql(
                    """
                    select subtotal, discount, tax, restaurant_fee, tip, total, order_number,
                           coupon_code, online_ordering_fee, dishpatch_fee, fee_payer
                    from orders where id = ?
                    """)
                .param(orderId)
                .query((rs, row) ->
                    List.of(
                        rs.getBigDecimal("subtotal").toPlainString(),
                        rs.getBigDecimal("discount").toPlainString(),
                        rs.getBigDecimal("tax").toPlainString(),
                        rs.getBigDecimal("restaurant_fee").toPlainString(),
                        rs.getBigDecimal("tip").toPlainString(),
                        rs.getBigDecimal("total").toPlainString(),
                        rs.getString("order_number"),
                        rs.getString("coupon_code"),
                        rs.getBigDecimal("online_ordering_fee").toPlainString(),
                        rs.getBigDecimal("dishpatch_fee").toPlainString(),
                        rs.getString("fee_payer")))
                .single())
        .containsExactly(
            "21.50",
            "2.00",
            "1.56",
            "1.00",
            "3.00",
            "26.06",
            "MS-1",
            code,
            "1.00",
            "1.00",
            "CUSTOMER_PLATFORM_FEE");
    assertThat(
            jdbc.sql(
                    """
                    select item_name, unit_price, quantity from order_items where order_id = ?
                    order by item_name
                    """)
                .param(orderId)
                .query((rs, row) ->
                    "%s %s x%d"
                        .formatted(
                            rs.getString(1), rs.getBigDecimal(2).toPlainString(), rs.getInt(3)))
                .list())
        .containsExactly("Burger 9.50 x2", "Cola 2.50 x1");
    assertThat(count("order_status_history")).isOne();
    assertThat(
            jdbc.sql("select status from coupon_redemptions where order_id = ?")
                .param(orderId)
                .query(String.class)
                .single())
        .isEqualTo("RESERVED");
    assertThat(events.stream(OrderPlaced.class).filter(e -> e.orderId().equals(orderId)))
        .hasSize(1);
  }

  @Test
  void concurrentOrders_againstOneCoupon_placeNoMoreThanItsUses_andTheRestLeaveNothing()
      throws Exception {
    int uses = 2;
    int guests = 6;
    String code = coupon(uses);
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(guests);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < guests; i++) {
        OrderCustomer guest = guest();
        String key = TestData.hex(16);
        results.add(
            pool.submit(() -> {
              start.await();
              try {
                inOwner(() -> checkout.place(order(code), guest, OrderSource.WEBSITE, key));
                return true;
              } catch (DomainException refused) {
                return false;
              }
            }));
      }
      start.countDown();
      int placed = 0;
      for (Future<Boolean> result : results) {
        placed += result.get() ? 1 : 0;
      }

      assertThat(placed).isEqualTo(uses);
      assertThat(count("orders")).isEqualTo(uses);
      assertThat(count("order_items")).isEqualTo(uses * 2L);
      assertThat(count("order_status_history")).isEqualTo(uses);
      assertThat(count("coupon_redemptions")).isEqualTo(uses);
      assertThat(count("idempotency_keys")).isEqualTo(uses);
      assertThat(
              jdbc.sql("select uses_count from coupons where tenant_id = ? and code = ?")
                  .param(tenants.owner().getId())
                  .param(code)
                  .query(Integer.class)
                  .single())
          .isEqualTo(uses);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void concurrentRetries_withOneKey_placeOneOrder_andReplayItToTheRest() throws Exception {
    int retries = 4;
    OrderCustomer guest = guest();
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(retries);
    try {
      List<Future<Placed>> results = new ArrayList<>();
      for (int i = 0; i < retries; i++) {
        results.add(
            pool.submit(() -> {
              start.await();
              return inOwner(
                  () -> checkout.place(order(null), guest, OrderSource.WEBSITE, "key-retry"));
            }));
      }
      start.countDown();
      List<Placed> placed = new ArrayList<>();
      for (Future<Placed> result : results) {
        placed.add(result.get());
      }

      assertThat(placed)
          .extracting(p -> p.detail().order().id())
          .containsOnly(placed.getFirst().detail().order().id());
      assertThat(placed).filteredOn(p -> !p.replayed()).hasSize(1);
      assertThat(count("orders")).isOne();
      assertThat(count("order_status_history")).isOne();
      assertThat(count("idempotency_keys")).isOne();
      assertThat(placed.getFirst().detail().order().orderNumber()).isEqualTo("MS-1");
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void anotherTenant_cannotOrderFromThisTenantsLocation_andWritesNothing() {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(status ->
                        checkout.place(order(null), guest(), OrderSource.WEBSITE, "key-eve"))));

    assertThat(count("orders")).isZero();
    assertThat(count("order_status_history")).isZero();
    assertThat(count("idempotency_keys")).isZero();
    assertThat(
            jdbc.sql("select count(*) from orders where tenant_id = ?")
                .param(tenants.other().getId())
                .query(Long.class)
                .single())
        .isZero();
  }

  private PlaceOrder order(String couponCode) {
    return new PlaceOrder(
        new Cart(
            locationId,
            Fulfillment.PICKUP,
            null,
            List.of(
                new Cart.Line(menu.burgerId(), 2, List.of(), "No onions"),
                new Cart.Line(menu.colaId(), 1, List.of(), "")),
            null,
            false),
        PaymentMethod.ONLINE,
        new BigDecimal("3.00"),
        Optional.ofNullable(couponCode),
        "",
        null,
        null,
        0);
  }

  private static OrderCustomer guest() {
    return new OrderCustomer.Guest(TestData.fullName(), TestData.email(), "+12125550123");
  }

  /** The tenant's 2.00 coupon, limited to some uses or to none, and its code. */
  private String coupon(Integer maxUses) {
    UUID id = OrderFixtures.coupon(jdbc, tenants.owner().getId());
    jdbc.sql("update coupons set max_uses = :max where id = :id")
        .param("max", maxUses)
        .param("id", id)
        .update();
    return jdbc.sql("select code from coupons where id = ?").param(id).query(String.class).single();
  }

  private long count(String table) {
    return jdbc.sql("select count(*) from %s where tenant_id = ?".formatted(table))
        .param(tenants.owner().getId())
        .query(Long.class)
        .single();
  }

  /** A location open every hour of every day, with tax, a service fee and online payment. */
  private static Location openLocation() {
    Location location =
        new Location(
            "main-street",
            "Main Street",
            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
            "+12125550123",
            ZoneId.of("America/New_York"),
            Currency.getInstance("USD"),
            "MS-");
    location.replaceWeeklyHours(
        Arrays.stream(DayOfWeek.values())
            .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
            .toList());
    BigDecimal zero = new BigDecimal("0.00");
    location.changeOrderingRules(
        new OrderingRules(
            new BigDecimal("0.08"),
            new BigDecimal("1.00"),
            new BigDecimal("4.00"),
            zero,
            null,
            null,
            30,
            null,
            null,
            0,
            true,
            true));
    return location;
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}
