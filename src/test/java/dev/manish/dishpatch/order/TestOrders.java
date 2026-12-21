package dev.manish.dishpatch.order;

import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.application.OrderPlacement;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/** Places a guest pickup order at a location, for tests in other modules that need one. */
public final class TestOrders {

  private TestOrders() {}

  /**
   * Places an order the way checkout does, so {@link OrderPlaced} is published.
   *
   * @param beans the application context
   * @param tenantId the tenant
   * @param locationId the location
   * @param orderNumber the order number
   * @return the order id
   */
  // The scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  public static UUID place(
      ApplicationContext beans, UUID tenantId, UUID locationId, String orderNumber) {
    TransactionTemplate transactions = beans.getBean(TransactionTemplate.class);
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transactions.execute(status -> {
        OrderMenu menu =
            OrderMenu.save(
                beans.getBean(MenuCategoryRepository.class),
                beans.getBean(MenuItemRepository.class),
                beans.getBean(ModifierGroupRepository.class));
        return beans
            .getBean(OrderPlacement.class)
            .place(
                OrderFixtures.guestPickup(
                    locationId,
                    menu.burgerId(),
                    menu.colaId(),
                    menu.cheeseId(),
                    orderNumber,
                    OrderFixtures.coupon(
                        JdbcClient.create(beans.getBean(DataSource.class)), tenantId)))
            .getId();
      });
    }
  }
}
