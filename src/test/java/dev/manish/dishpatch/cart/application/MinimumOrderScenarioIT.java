package dev.manish.dishpatch.cart.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.cart.Cart;
import dev.manish.dishpatch.cart.CartChecks;
import dev.manish.dishpatch.cart.CartErrorCode;
import dev.manish.dishpatch.location.application.DeliveryZones;
import dev.manish.dishpatch.location.domain.DeliveryZone;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.domain.MenuCategory;
import dev.manish.dishpatch.menu.domain.MenuItem;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.ScenarioColumns;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The golden minimum order scenarios (KAN-95): pickup and delivery minimums, each falling back to
 * the shared one, checked through the cart checks against a real location; a subtotal equal to the
 * minimum is enough.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class MinimumOrderScenarioIT {

  private static final String ROWS = "/scenarios/pricing/minimum-order.csv";

  @Autowired private CartChecks carts;
  @Autowired private DeliveryZones zones;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  private TwoTenants tenants;

  @AfterEach
  void removeTenants() {
    if (tenants == null) {
      return;
    }
    JdbcClient jdbc = JdbcClient.create(dataSource);
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : CartFixtures.TABLES) {
      jdbc.sql("delete from %s where tenant_id in (:ids)".formatted(table))
          .param("ids", ids)
          .update();
    }
    // The tenants stay: the audit log the location changes wrote is append-only.
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ROWS, numLinesToSkip = 1)
  void minimumOrder(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ROWS);
    tenants =
        TwoTenants.create(
            tenantRepository, "min-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    BigDecimal subtotal = new BigDecimal(columns.get(row, "subtotal"));
    Fulfillment fulfillment =
        Fulfillment.valueOf(columns.get(row, "fulfillment").toUpperCase(Locale.ROOT));
    UUID[] ids =
        inOwner(() -> {
          UUID location =
              locations
                  .save(
                      CartFixtures.openAllWeek(
                          "main",
                          CartFixtures.rules(
                              amount(columns, row, "min_order_amount", BigDecimal.ZERO),
                              amount(columns, row, "pickup_min_order_amount", null),
                              amount(columns, row, "delivery_min_order_amount", null))))
                  .getId();
          zones.create(
              location,
              DeliveryZone.Shape.area(CartFixtures.ZONE),
              new DeliveryZone.Terms("Downtown", null, null));
          UUID category = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
          UUID item = items.save(MenuItem.brandWide(category, "Dish", "", subtotal, 0)).getId();
          return new UUID[] {location, item};
        });
    Cart cart =
        new Cart(
            ids[0],
            fulfillment,
            fulfillment == Fulfillment.DELIVERY
                ? new Cart.Delivery(
                    null, CartFixtures.INSIDE.latitude(), CartFixtures.INSIDE.longitude())
                : null,
            List.of(new Cart.Line(ids[1], 1, List.of(), "")),
            null,
            false);

    if ("ACCEPTED".equals(columns.get(row, "outcome"))) {
      assertThat(inOwner(() -> carts.check(cart)).subtotal().amount())
          .isEqualByComparingTo(subtotal);
    } else {
      assertThat(columns.get(row, "outcome")).isEqualTo("REJECTED_BELOW_MINIMUM");
      assertThatThrownBy(() -> inOwner(() -> carts.check(cart)))
          .isInstanceOfSatisfying(
              DomainException.class,
              e -> assertThat(e.code()).isEqualTo(CartErrorCode.BELOW_MINIMUM_ORDER));
    }
  }

  private static BigDecimal amount(
      ScenarioColumns columns, ArgumentsAccessor row, String column, BigDecimal unset) {
    return columns.find(row, column).map(BigDecimal::new).orElse(unset);
  }

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), () -> transaction.execute(status -> work.get()));
  }
}
