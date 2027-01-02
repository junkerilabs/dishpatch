package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.BackgroundTasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.ArrayList;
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
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coupon uses against the real schema (KAN-103): the counter moves with each use, limits hold under
 * concurrent checkouts, and a given-back use frees a place (BR-014).
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class CouponReservationsIT {

  private static final Money TWO = Money.of("2.00", "USD");
  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";
  private static final List<String> TABLES =
      Stream.of(
              List.of(
                  "coupon_redemptions",
                  "order_status_history",
                  "order_item_modifiers",
                  "order_items",
                  "orders",
                  "coupon_scopes",
                  "coupons"),
              OrderMenu.TABLES,
              List.of("user_roles", "users", "sales_days", "locations"))
          .flatMap(List::stream)
          .toList();

  @Autowired private CouponUsage usage;
  @Autowired private OrderRepository orders;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private LocationRepository locations;
  @Autowired private UserRepository users;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID locationId;
  private UUID customerId;
  private OrderMenu menu;
  private int orderNumber;

  @BeforeEach
  void createLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "use-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    inOwner(() -> {
      locationId = locations.save(location()).getId();
      menu = OrderMenu.save(categories, items, groups);
      customerId =
          users.save(new User(TestData.email(), HASH, TestData.fullName(), Role.CUSTOMER)).getId();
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
  void use_isHeldKeptAndGivenBackOnce() {
    UUID coupon = coupon(null, null);
    UUID order = order(coupon);

    inOwner(() -> {
      usage.reserve(checked(coupon), order, Optional.of(customerId));
      return null;
    });
    assertThat(usesCount(coupon)).isOne();
    assertThat(status(order)).isEqualTo("RESERVED");

    inOwner(() -> {
      usage.markUsed(order);
      return null;
    });
    assertThat(status(order)).isEqualTo("USED");

    inOwner(() -> {
      usage.release(order);
      usage.release(order);
      usage.markUsed(order);
      return null;
    });
    assertThat(status(order)).isEqualTo("RELEASED");
    assertThat(usesCount(coupon)).isZero();
  }

  @Test
  void reserve_refusesTheUseAfterTheLast() {
    UUID coupon = coupon(1, null);
    UUID first = order(coupon);
    UUID second = order(coupon);
    inOwner(() -> {
      usage.reserve(checked(coupon), first, Optional.empty());
      return null;
    });

    assertRefused(
        () -> reserve(coupon, second, Optional.empty()), CouponErrorCode.COUPON_NOT_VALID);
    assertThat(usesCount(coupon)).isOne();

    inOwner(() -> {
      usage.release(first);
      return null;
    });
    reserve(coupon, second, Optional.empty());
    assertThat(usesCount(coupon)).isOne();
  }

  @Test
  void reserve_refusesSecondUseOfOneTimeCoupons_andTakesNothing() {
    UUID coupon = coupon(null, 1);
    UUID first = order(coupon);
    UUID second = order(coupon);
    reserve(coupon, first, Optional.of(customerId));

    assertRefused(
        () -> reserve(coupon, second, Optional.of(customerId)),
        CouponErrorCode.COUPON_ALREADY_USED);
    assertThat(usesCount(coupon)).isOne();
    reserve(coupon, second, Optional.empty());
    assertThat(usesCount(coupon)).isEqualTo(2);
  }

  @Test
  void reserve_refusesArchivedOrMissingCoupons() {
    UUID coupon = coupon(null, null);
    UUID order = order(coupon);
    jdbc.sql("update coupons set archived_at = now() where id = ?").param(coupon).update();

    assertRefused(() -> reserve(coupon, order, Optional.empty()), CouponErrorCode.COUPON_NOT_VALID);
    assertRefused(
        () -> reserve(UUID.randomUUID(), order, Optional.empty()),
        CouponErrorCode.COUPON_NOT_VALID);
  }

  @Test
  void reserve_refusesCouponChangedSinceItWasChecked() {
    UUID coupon = coupon(null, null);
    UUID order = order(coupon);
    CouponQuote checked = checked(coupon);
    jdbc.sql("update coupons set amount_off = 1.00, version = version + 1 where id = ?")
        .param(coupon)
        .update();

    assertRefused(
        () ->
            inOwner(() -> {
              usage.reserve(checked, order, Optional.empty());
              return null;
            }),
        CouponErrorCode.COUPON_NOT_VALID);
    assertThat(usesCount(coupon)).isZero();
    reserve(coupon, order, Optional.empty());
    assertThat(usesCount(coupon)).isOne();
  }

  /** Two first orders at once both pass the check; only one of them may use the coupon. */
  @Test
  void reserve_refusesSecondUseOfFirstOrderCoupons() {
    UUID coupon = coupon(null, null);
    jdbc.sql("update coupons set first_order_only = true where id = ?").param(coupon).update();
    UUID first = order(coupon);
    UUID second = order(coupon);
    reserve(coupon, first, Optional.of(customerId));

    assertRefused(
        () -> reserve(coupon, second, Optional.of(customerId)),
        CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
    assertThat(usesCount(coupon)).isOne();
  }

  /** Each coupon is used once, but a guest has one first order. */
  @RepeatedTest(3)
  void reserve_givesOneFirstOrderCoupon_whenTwoAreUsedAtOnce() throws Exception {
    List<UUID> coupons = List.of(coupon(null, null), coupon(null, null));
    jdbc.sql("update coupons set first_order_only = true where id in (:ids)")
        .param("ids", coupons)
        .update();
    List<UUID> orderIds = coupons.stream().map(this::order).toList();
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
      List<Future<Boolean>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        UUID coupon = coupons.get(i);
        UUID order = orderIds.get(i);
        results.add(
            pool.submit(() -> {
              start.await();
              try {
                reserve(coupon, order, Optional.of(customerId));
                return true;
              } catch (DomainException refused) {
                assertThat(refused.code()).isEqualTo(CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
                return false;
              }
            }));
      }
      start.countDown();

      assertThat(List.of(results.get(0).get(), results.get(1).get()))
          .containsExactlyInAnyOrder(true, false);
    }
    assertThat(usesCount(coupons.get(0)) + usesCount(coupons.get(1))).isOne();
  }

  @Test
  void reserve_neverTakesMoreUsesThanTheLimit_underConcurrentCheckouts() throws Exception {
    int limit = 3;
    int checkouts = 10;
    UUID coupon = coupon(limit, null);
    List<UUID> orderIds = new ArrayList<>();
    for (int i = 0; i < checkouts; i++) {
      orderIds.add(order(coupon));
    }
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(checkouts);
    try {
      List<Future<Boolean>> results = new ArrayList<>();
      for (UUID orderId : orderIds) {
        results.add(
            pool.submit(() -> {
              start.await();
              try {
                reserve(coupon, orderId, Optional.empty());
                return true;
              } catch (DomainException refused) {
                return false;
              }
            }));
      }
      start.countDown();
      int taken = 0;
      for (Future<Boolean> result : results) {
        taken += result.get() ? 1 : 0;
      }

      assertThat(taken).isEqualTo(limit);
      assertThat(usesCount(coupon)).isEqualTo(limit);
    } finally {
      pool.shutdownNow();
    }
  }

  /** The coupon as a checkout reads it now, before it holds a use. */
  private CouponQuote checked(UUID coupon) {
    long version =
        jdbc.sql("select version from coupons where id = ?")
            .param(coupon)
            .query(Long.class)
            .optional()
            .orElse(0L);
    return new CouponQuote(coupon, version, "SAVE2", TWO);
  }

  private void reserve(UUID coupon, UUID order, Optional<UUID> customer) {
    inOwner(() -> {
      usage.reserve(checked(coupon), order, customer);
      return null;
    });
  }

  private UUID coupon(Integer maxUses, Integer perCustomer) {
    UUID id = OrderFixtures.saveCoupon(jdbc, tenants.owner().getId());
    jdbc.sql(
            """
            update coupons set code = :code, max_uses = :max, max_uses_per_customer = :per
            where id = :id
            """)
        .param("code", "C%s".formatted(id.toString().substring(0, 8)))
        .param("max", maxUses)
        .param("per", perCustomer)
        .param("id", id)
        .update();
    return id;
  }

  private UUID order(UUID coupon) {
    orderNumber++;
    String number = "MS-%d".formatted(orderNumber);
    return inOwner(() ->
        orders
            .save(
                Order.place(
                    OrderFixtures.guestPickup(
                        locationId,
                        menu.burgerId(),
                        menu.colaId(),
                        menu.cheeseId(),
                        number,
                        coupon)))
            .getId());
  }

  private int usesCount(UUID coupon) {
    return jdbc.sql("select uses_count from coupons where id = ?")
        .param(coupon)
        .query(Integer.class)
        .single();
  }

  private String status(UUID order) {
    return jdbc.sql("select status from coupon_redemptions where order_id = ?")
        .param(order)
        .query(String.class)
        .single();
  }

  private static void assertRefused(Runnable attempt, CouponErrorCode code) {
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
