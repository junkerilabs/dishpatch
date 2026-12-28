package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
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
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checks coupons against the real schema: codes matched without case and unique without case,
 * limits saved and read back, a customer's uses counted from their orders, and tenants kept apart.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class CouponValidationIT {

  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";
  private static final Instant STARTED = Instant.parse("2026-01-01T00:00:00Z");
  private static final List<String> TABLES =
      List.of(
          "coupon_redemptions",
          "order_status_history",
          "order_item_modifiers",
          "order_items",
          "orders",
          "coupon_scopes",
          "coupons",
          "menu_item_modifier_groups",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_items",
          "menu_categories",
          "user_roles",
          "users",
          "sales_days",
          "locations");

  @Autowired private CouponValidation validation;
  @Autowired private CouponRepository coupons;
  @Autowired private OrderRepository orders;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private UserRepository users;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID locationId;
  private UUID categoryId;
  private UUID burgerId;
  private UUID colaId;
  private UUID cheeseId;
  private UUID customerId;

  @BeforeEach
  void createMenu() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "cpn-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    inOwner(() -> {
      locationId = locations.save(location()).getId();
      categoryId = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
      ModifierGroup extras = ModifierGroup.brandWide("Extras");
      extras.addChoice("Cheese", BigDecimal.ONE);
      cheeseId = groups.saveAndFlush(extras).getChoices().get(0).getId();
      burgerId =
          items
              .save(MenuItem.brandWide(categoryId, "Burger", "", new BigDecimal("9.50"), 0))
              .getId();
      colaId =
          items.save(MenuItem.brandWide(categoryId, "Cola", "", new BigDecimal("2.50"), 1)).getId();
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
  void check_matchesTheCodeWithoutCaseAndWorksOutTheDiscountOnEligibleLines() {
    UUID id =
        inOwner(() ->
            coupons
                .save(
                    Coupon.create(
                        "Lunch20",
                        "Weekday lunch",
                        percentOff("20"),
                        new CouponScopes(
                            Set.of(locationId), Set.of(customerId), Set.of(burgerId), Set.of())))
                .getId());

    CouponQuote quote =
        inOwner(() -> validation.check(check(" LUNCH20 ", Optional.of(customerId))));

    assertThat(quote.couponId()).isEqualTo(id);
    assertThat(quote.code()).isEqualTo("Lunch20");
    // 20 percent of the burger line only (10.50), not the cola.
    assertThat(quote.discount()).isEqualTo(Money.of("2.10", "USD"));
  }

  @Test
  void save_keepsEveryKindOfLimit() {
    CouponScopes scopes =
        new CouponScopes(
            Set.of(locationId), Set.of(customerId), Set.of(burgerId), Set.of(categoryId));
    inOwner(() -> coupons.save(Coupon.create("ALL", null, percentOff("5"), scopes)));

    Coupon found = inOwner(() -> coupons.findByCode("all").orElseThrow());

    assertThat(found.scopes()).isEqualTo(scopes);
    assertThat(found.getDescription()).isEmpty();
    assertThat(found.getUsesCount()).isZero();
  }

  @Test
  void save_refusesCodesThatDifferOnlyInCase() {
    inOwner(() -> coupons.save(Coupon.create("SAVE10", null, percentOff("10"), CouponScopes.OPEN)));

    assertThatThrownBy(() ->
            inOwner(() ->
                coupons.save(Coupon.create("save10", null, percentOff("10"), CouponScopes.OPEN))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void check_countsTheCustomersHeldUsesButNotReleasedOnes() {
    CouponTerms oneTime =
        new CouponTerms(
            CouponType.FIXED_AMOUNT,
            null,
            new BigDecimal("2.00"),
            null,
            null,
            null,
            null,
            STARTED,
            null,
            null,
            1,
            false);
    UUID couponId =
        inOwner(
            () -> coupons.save(Coupon.create("ONCE", null, oneTime, CouponScopes.OPEN)).getId());
    redeem(couponId, "MS-1", "RELEASED");

    assertThat(inOwner(() -> validation.check(check("once", Optional.of(customerId))).discount()))
        .isEqualTo(Money.of("2.00", "USD"));

    redeem(couponId, "MS-2", "RESERVED");

    assertRefused(
        () -> inOwner(() -> validation.check(check("once", Optional.of(customerId)))),
        CouponErrorCode.COUPON_ALREADY_USED);
  }

  @Test
  void check_zeroDiscount_isRefusedAndSpendsNoUse() {
    CouponTerms spend =
        new CouponTerms(
            CouponType.SPEND_X_GET_Y,
            null,
            new BigDecimal("5.00"),
            new BigDecimal("30.00"),
            null,
            null,
            null,
            STARTED,
            null,
            1,
            null,
            false);
    UUID spendId =
        inOwner(
            () -> coupons.save(Coupon.create("SPEND30", null, spend, CouponScopes.OPEN)).getId());
    // The cart in check() totals 13.00, under the 30.00 spend (BR-024).
    assertRefused(
        () -> inOwner(() -> validation.check(check("SPEND30", Optional.of(customerId)))),
        CouponErrorCode.COUPON_NO_DISCOUNT);
    assertThat(inOwner(() -> coupons.findById(spendId).orElseThrow().getUsesCount())).isZero();

    // A real menu item that is not in the cart, so the free item takes nothing off.
    UUID dessertId =
        inOwner(() ->
            items
                .save(MenuItem.brandWide(categoryId, "Dessert", "", new BigDecimal("4.00"), 2))
                .getId());
    CouponTerms freeItem =
        new CouponTerms(
            CouponType.FREE_ITEM,
            null,
            null,
            null,
            dessertId,
            null,
            null,
            STARTED,
            null,
            1,
            null,
            false);
    inOwner(() -> coupons.save(Coupon.create("FREEBIE", null, freeItem, CouponScopes.OPEN)));
    assertRefused(
        () -> inOwner(() -> validation.check(check("FREEBIE", Optional.of(customerId)))),
        CouponErrorCode.COUPON_NO_DISCOUNT);
  }

  @Test
  void check_findsNoCouponOfAnotherTenant() {
    inOwner(() -> coupons.save(Coupon.create("MINE", null, percentOff("10"), CouponScopes.OPEN)));

    assertRefused(
        () ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(
                        status -> validation.check(check("MINE", Optional.empty())))),
        CouponErrorCode.COUPON_NOT_FOUND);
  }

  @Test
  void schema_refusesTermsThatDoNotFitTheType() {
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into coupons (id, tenant_id, code, type, percent_off, amount_off,
                                         valid_from)
                    values (:id, :tenant, 'BAD', 'PERCENTAGE', 10, 2, now())
                    """)
                .param("id", UUID.randomUUID())
                .param("tenant", tenants.owner().getId())
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  /** Writes an order for the customer that holds a use of the coupon in the given state. */
  private void redeem(UUID couponId, String orderNumber, String status) {
    UUID orderId =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, orderNumber, couponId)))
                .getId());
    jdbc.sql(
            """
            insert into coupon_redemptions (id, tenant_id, coupon_id, order_id, customer_id, status,
                                            discount, currency)
            values (:id, :tenant, :coupon, :order, :customer, :status, 2.00, 'USD')
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenants.owner().getId())
        .param("coupon", couponId)
        .param("order", orderId)
        .param("customer", customerId)
        .param("status", status)
        .update();
  }

  private CouponCheck check(String code, Optional<UUID> customer) {
    return new CouponCheck(
        code,
        locationId,
        customer,
        false,
        List.of(
            new CouponLine(burgerId, categoryId, usd("9.50"), usd("10.50")),
            new CouponLine(colaId, categoryId, usd("2.50"), usd("2.50"))));
  }

  private static CouponTerms percentOff(String percent) {
    return new CouponTerms(
        CouponType.PERCENTAGE,
        new BigDecimal(percent),
        null,
        null,
        null,
        null,
        null,
        STARTED,
        null,
        null,
        null,
        false);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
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
