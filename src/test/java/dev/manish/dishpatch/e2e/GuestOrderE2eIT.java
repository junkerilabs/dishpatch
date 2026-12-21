package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.GuestOrders;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Guests check their order over real HTTP without an account (KAN-208): by the order number and
 * their email, or by the link from their confirmation, and never anyone else's order.
 */
class GuestOrderE2eIT extends ApiE2eTest {

  private static final String PATH = "/api/v1/orders/lookup";

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private GuestOrders guestOrders;
  @Autowired private OrderRepository orders;
  @Autowired private OrderStatusChangeRepository history;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void guests_findTheirOrderByNumberAndEmailOrByLink_andNothingElse() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    final UUID coupon = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());
    final UUID order =
        save(
            tenant,
            menu ->
                OrderFixtures.guestPickup(
                    location, menu.burgerId(), menu.colaId(), menu.cheeseId(), "MS-7", coupon));
    final UUID staff = saveUser(tenant, newEmail(), Role.STAFF).getId();
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              history.save(OrderStatusChange.placed(order, OrderFixtures.PLACED_AT));
              return history.save(
                  OrderStatusChange.byUser(
                      order,
                      OrderStatus.PENDING,
                      OrderStatus.CONFIRMED,
                      staff,
                      "Kitchen has it",
                      OrderFixtures.PLACED_AT.plusSeconds(60)));
            }));
    // A link works for 30 days after the order, so the fixture's order is moved to today.
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = now() where id = :id")
        .param("id", order)
        .update();
    long version = version(order);
    String token = TwoTenants.as(tenant, () -> guestOrders.issueLink(order));
    // A later email's link is a new one, and the first email's link still opens the order.
    String later = TwoTenants.as(tenant, () -> guestOrders.issueLink(order));
    assertThat(later).isNotEqualTo(token);
    // Issuing a link leaves the version staff send in If-Match as it was, and no other restaurant
    // can issue one for this order.
    assertThat(version(order)).isEqualTo(version);
    Tenant other = newTenant();
    assertThatThrownBy(() -> TwoTenants.as(other, () -> guestOrders.issueLink(order)))
        .isInstanceOf(DomainException.class);
    ApiSession guest = browser(tenant);

    var found =
        lookUp(guest, "MS-7", OrderFixtures.GUEST_EMAIL.toUpperCase(Locale.ROOT))
            .expectStatus()
            .isOk()
            .expectHeader()
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .expectBody()
            .returnResult();
    JsonNode body = JsonMapper.shared().readTree(found.getResponseBody());
    assertThat(body.get("id").asString()).isEqualTo(order.toString());
    assertThat(body.get("guest").get("email").asString()).isEqualTo(OrderFixtures.GUEST_EMAIL);
    JsonNode confirmed = body.get("history").get(1);
    assertThat(confirmed.get("to").asString()).isEqualTo("CONFIRMED");
    assertThat(confirmed.get("reason").asString()).isEqualTo("Kitchen has it");
    assertThat(confirmed.hasNonNull("changedBy")).isFalse();
    assertThat(new String(found.getResponseBody(), java.nio.charset.StandardCharsets.UTF_8))
        .doesNotContain(staff.toString());

    guest
        .get(byLink(token))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo("MS-7");
    guest
        .get(byLink(later))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orderNumber")
        .isEqualTo("MS-7");
    lookUp(guest, "MS-7", TestData.email())
        .expectStatus()
        .isNotFound()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_NOT_FOUND");
    guest.get(byLink("%sx".formatted(token))).expectStatus().isNotFound();

    ApiSession elsewhere = browser(newTenant());
    lookUp(elsewhere, "MS-7", OrderFixtures.GUEST_EMAIL).expectStatus().isNotFound();
    elsewhere.get(byLink(token)).expectStatus().isNotFound();
  }

  @Test
  void signedInCustomersOrders_cannotBeFoundAsGuestOrders() {
    Tenant tenant = newTenant();
    final UUID location = stripeAccounts.saveLocation(tenant);
    final UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    save(
        tenant,
        menu -> OrderFixtures.customerPickupPaidOnline(location, customer, menu.colaId(), "MS-8"));

    lookUp(browser(tenant), "MS-8", OrderFixtures.GUEST_EMAIL).expectStatus().isNotFound();
  }

  private long version(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select version from orders where id = :id")
        .param("id", order)
        .query(Long.class)
        .single();
  }

  private static String byLink(String token) {
    return "%s/%s".formatted(PATH, token);
  }

  private ResponseSpec lookUp(ApiSession session, String orderNumber, String email) {
    return session.post(PATH, Map.of("orderNumber", orderNumber, "email", email));
  }

  private UUID save(Tenant tenant, Function<OrderMenu, NewOrder> order) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              OrderMenu menu = OrderMenu.save(categories, items, groups);
              return orders.saveAndFlush(Order.place(order.apply(menu))).getId();
            }));
  }
}
