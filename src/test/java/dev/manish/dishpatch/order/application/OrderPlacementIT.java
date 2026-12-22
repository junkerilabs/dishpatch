package dev.manish.dishpatch.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderLookup;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.DishpatchFee;
import dev.manish.dishpatch.pricing.FeeBreakdown;
import dev.manish.dishpatch.pricing.FeePayer;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.support.TransactionTemplate;

/** Placing an order against the real database, and reading it back for other modules. */
@SpringBootTest
@RecordApplicationEvents
@Import(PostgresContainerConfiguration.class)
class OrderPlacementIT {

  @Autowired private OrderPlacement placement;
  @Autowired private OrderLookup lookup;
  @Autowired private OrderRepository orders;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TenantRepository tenants;
  @Autowired private TransactionTemplate transactions;
  @Autowired private ApplicationEvents events;
  @Autowired private DataSource dataSource;

  @Test
  void placedOrders_publishOrderPlaced_andReadBackWithTheirLines() {
    String slug = "plc-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    Tenant tenant = tenants.save(new Tenant(slug, slug));
    UUID couponId = OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId());

    UUID orderId =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  UUID location = locations.save(location()).getId();
                  OrderMenu menu = OrderMenu.save(categories, items, groups);
                  Order order =
                      placement.place(
                          OrderFixtures.guestPickup(
                              location,
                              menu.burgerId(),
                              menu.colaId(),
                              menu.cheeseId(),
                              "MS-1",
                              couponId));
                  return order.getId();
                }));

    assertThat(events.stream(OrderPlaced.class))
        .singleElement()
        .satisfies(event -> assertThat(event.orderId()).isEqualTo(orderId));
    OrderView view =
        TwoTenants.as(
            tenant, () -> transactions.execute(status -> lookup.find(orderId).orElseThrow()));
    assertThat(view.orderNumber()).isEqualTo("MS-1");
    assertThat(view.lines()).hasSize(2);
    assertThat(view.lines().get(0).modifiers()).hasSize(1);
  }

  @ParameterizedTest
  @EnumSource(FeePayer.class)
  void eachFeePayer_storesItsFeeSnapshot_whichLaterSettingChangesLeaveAlone(FeePayer payer) {
    String slug = "fee-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    Tenant tenant = tenants.save(new Tenant(slug, slug));
    JdbcClient jdbc = JdbcClient.create(dataSource);
    UUID couponId = OrderFixtures.saveCoupon(jdbc, tenant.getId());
    UUID planId = OrderFixtures.savePlan(jdbc);
    DishpatchFee oneDollar = DishpatchFee.of(Money.of("1.00", "USD"));

    NewOrder[] placed = new NewOrder[1];
    UUID orderId =
        TwoTenants.as(
            tenant,
            () ->
                transactions.execute(status -> {
                  UUID location = locations.save(location()).getId();
                  OrderMenu menu = OrderMenu.save(categories, items, groups);
                  placed[0] =
                      OrderFixtures.withFees(
                          OrderFixtures.guestPickup(
                              location,
                              menu.burgerId(),
                              menu.colaId(),
                              menu.cheeseId(),
                              "MS-1",
                              couponId),
                          payer,
                          oneDollar,
                          Optional.of(planId));
                  return placement.place(placed[0]).getId();
                }));
    FeeBreakdown expected = placed[0].fees();
    jdbc.sql("update locations set fee_payer = 'RESTAURANT' where tenant_id = ?")
        .param(tenant.getId())
        .update();

    Order stored =
        TwoTenants.as(
            tenant, () -> transactions.execute(status -> orders.findById(orderId).orElseThrow()));
    assertThat(stored.getFees())
        .usingRecursiveComparison()
        .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
        .isEqualTo(expected);
    assertThat(stored.getPlanId()).contains(planId);
    assertThat(stored.getOnlineOrderingFee()).isEqualTo(expected.serviceFee());
    assertThat(stored.getTotal())
        .isEqualTo(placed[0].breakdown().total().plus(expected.serviceFee()))
        .isEqualTo(expected.charge());
    assertThat(expected.dishpatchFee()).isEqualTo(Money.of("1.00", "USD"));
    assertThat(expected.serviceFee())
        .isEqualTo(
            switch (payer) {
              case RESTAURANT -> Money.of("0.00", "USD");
              // Option 3's service fee is the Dishpatch fee too; its credit card surcharge is
              // added only for a credit card (KAN-238), which an order placed here has none of.
              case CUSTOMER_PLATFORM_FEE, CUSTOMER_SERVICE_FEE_AND_SURCHARGE ->
                  Money.of("1.00", "USD");
            });
  }

  private static Location location() {
    return new Location(
        "main",
        "Main Street",
        new PostalAddress("1 Main St", null, "New York", "NY", "10001", "US"),
        "+12125550123",
        ZoneId.of("America/New_York"),
        Currency.getInstance("USD"),
        "MS-");
  }
}
