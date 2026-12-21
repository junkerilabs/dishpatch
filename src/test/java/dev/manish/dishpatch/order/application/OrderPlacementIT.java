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
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.ZoneId;
import java.util.Currency;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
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
