package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.identity.domain.Role;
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
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Owners read how a coupon performs over real HTTP (KAN-211): counts by status, the uses page by
 * page with a cursor, and a CSV download.
 */
class CouponReportE2eIT extends ApiE2eTest {

  private static final Money TWO = Money.of("2.00", "USD");

  @Autowired private CouponUsage usage;
  @Autowired private OrderRepository orders;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void owner_readsStatsPagesUsesAndDownloadsThem() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    OrderMenu menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    final UUID held = use(tenant, location, menu, coupon, "MS-1");
    UUID kept = use(tenant, location, menu, coupon, "MS-2");
    UUID givenBack = use(tenant, location, menu, coupon, "MS-3");
    inTenant(
        tenant,
        () -> {
          usage.markUsed(kept);
          usage.release(givenBack);
        });
    ApiSession owner = signedIn(tenant, Role.OWNER);
    String reports = "/api/v1/coupons/%s".formatted(coupon);

    owner
        .get("%s/stats".formatted(reports))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.held")
        .isEqualTo(1)
        .jsonPath("$.used")
        .isEqualTo(1)
        .jsonPath("$.released")
        .isEqualTo(1)
        .jsonPath("$.discounts[0].currency")
        .isEqualTo("USD")
        .jsonPath("$.discounts[0].amount")
        .isEqualTo("2.00");

    JsonNode first = json(owner, "%s/uses?size=2".formatted(reports));
    assertThat(first.get("content")).hasSize(2);
    assertThat(first.get("content").get(0).get("orderId").asString())
        .isEqualTo(givenBack.toString());
    JsonNode second =
        json(owner, "%s/uses?size=2&cursor=%s".formatted(reports, first.get("next").asString()));
    assertThat(second.get("content")).hasSize(1);
    assertThat(second.get("content").get(0).get("orderId").asString()).isEqualTo(held.toString());
    assertThat(second.has("next")).isFalse();

    String csv =
        owner
            .get("%s/uses/export".formatted(reports))
            .expectStatus()
            .isOk()
            .expectHeader()
            .contentTypeCompatibleWith("text/csv")
            .expectBody(String.class)
            .returnResult()
            .getResponseBody();
    assertThat(csv)
        .startsWith("usedAt,orderId,customerId,status,discount,currency\r\n")
        .contains("%s,,USED,2.00,USD".formatted(kept))
        .hasLineCount(4);
  }

  @Test
  void owner_isToldOfUnknownCouponsAndBadCursors() {
    Tenant tenant = newTenant();
    UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    ApiSession owner = signedIn(tenant, Role.OWNER);

    owner
        .get("/api/v1/coupons/%s/stats".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("NOT_FOUND");
    owner
        .get("/api/v1/coupons/%s/uses?cursor=nonsense".formatted(coupon))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  @Test
  void manager_cannotReadCouponReports() {
    Tenant tenant = newTenant();
    UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    ApiSession manager = signedIn(tenant, Role.MANAGER);

    manager.get("/api/v1/coupons/%s/stats".formatted(coupon)).expectStatus().isForbidden();
    manager.get("/api/v1/coupons/%s/uses/export".formatted(coupon)).expectStatus().isForbidden();
  }

  @Test
  void anotherRestaurantsOwner_seesNoCoupon_andNoneOfItsUses() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant);
    UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    OrderMenu menu =
        TwoTenants.as(
            tenant,
            () -> transactions.execute(status -> OrderMenu.save(categories, items, groups)));
    use(tenant, location, menu, coupon, "MS-1");
    ApiSession stranger = signedIn(newTenant(), Role.OWNER);
    String reports = "/api/v1/coupons/%s".formatted(coupon);

    for (String path :
        List.of(
            "%s/stats".formatted(reports),
            "%s/uses".formatted(reports),
            "%s/uses/export".formatted(reports))) {
      stranger
          .get(path)
          .expectStatus()
          .isNotFound()
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("NOT_FOUND");
    }
  }

  private UUID use(Tenant tenant, UUID location, OrderMenu menu, UUID coupon, String number) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              UUID order =
                  orders
                      .save(
                          Order.place(
                              OrderFixtures.guestPickup(
                                  location,
                                  menu.burgerId(),
                                  menu.colaId(),
                                  menu.cheeseId(),
                                  number,
                                  coupon)))
                      .getId();
              usage.reserve(new CouponQuote(coupon, 0, "SAVE2", TWO), order, Optional.empty());
              return order;
            }));
  }

  private void inTenant(Tenant tenant, Runnable work) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              work.run();
              return null;
            }));
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static JsonNode json(ApiSession session, String uri) {
    byte[] body =
        session.get(uri).expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return JsonMapper.shared().readTree(body);
  }

  private UUID saveLocation(Tenant tenant) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                locations
                    .save(
                        new Location(
                            "main",
                            "Main Street",
                            new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
                            "+12125550123",
                            ZoneId.of("America/New_York"),
                            Currency.getInstance("USD"),
                            "MS-"))
                    .getId()));
  }
}
