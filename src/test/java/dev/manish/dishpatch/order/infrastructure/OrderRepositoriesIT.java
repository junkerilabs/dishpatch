package dev.manish.dishpatch.order.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatus;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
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
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Maps the order tables against the real schema, with the checks the database adds: totals that add
 * up, unique order numbers per location and references that stay within the tenant.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class OrderRepositoriesIT {

  private static final String HASH =
      "{bcrypt}$2a$12$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234";
  private static final List<String> TABLES =
      List.of(
          "idempotency_keys",
          "order_number_sequences",
          "order_status_history",
          "order_item_modifiers",
          "order_items",
          "orders",
          "menu_item_modifier_groups",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_items",
          "menu_categories",
          "user_roles",
          "users",
          "locations");

  @Autowired private OrderRepository orders;
  @Autowired private OrderStatusChangeRepository history;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private UserRepository users;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID locationId;
  private UUID burgerId;
  private UUID colaId;
  private UUID cheeseId;

  @BeforeEach
  void createMenu() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(tenantRepository, "ord-" + UUID.randomUUID().toString().substring(0, 8));
    inOwner(() -> {
      locationId = locations.save(location()).getId();
      UUID category = categories.save(MenuCategory.brandWide("Mains", "", 0)).getId();
      ModifierGroup extras = ModifierGroup.brandWide("Extras");
      extras.addChoice("Cheese", BigDecimal.ONE);
      ModifierGroup savedExtras = groups.saveAndFlush(extras);
      cheeseId = savedExtras.getChoices().get(0).getId();
      burgerId =
          items.save(MenuItem.brandWide(category, "Burger", "", new BigDecimal("9.50"), 0)).getId();
      colaId =
          items.save(MenuItem.brandWide(category, "Cola", "", new BigDecimal("2.50"), 1)).getId();
      return null;
    });
  }

  @AfterEach
  void removeTenants() {
    List<UUID> ids = List.of(tenants.owner().getId(), tenants.other().getId());
    for (String table : TABLES) {
      jdbc.sql("delete from " + table + " where tenant_id in (:ids)").param("ids", ids).update();
    }
    jdbc.sql("delete from tenants where id in (:ids)").param("ids", ids).update();
  }

  @Test
  void save_guestOrder_roundTripsWithLinesModifiersAndHistory() {
    NewOrder placed = OrderFixtures.guestPickup(locationId, burgerId, colaId, cheeseId, "MS-1");

    UUID id =
        inOwner(() -> {
          Order order = orders.save(Order.place(placed));
          history.save(OrderStatusChange.placed(order.getId(), placed.placedAt()));
          return order.getId();
        });

    Order found = inOwner(() -> orders.findById(id).orElseThrow());
    assertThat(found.getId().version()).isEqualTo(7);
    assertThat(found.getBreakdown()).isEqualTo(placed.breakdown());
    assertThat(found.getCustomer()).isInstanceOf(OrderCustomer.Guest.class);
    assertThat(found.getCoupon()).isEqualTo(placed.coupon());
    assertThat(found.getLines()).hasSize(2);
    assertThat(inOwner(() -> orders.findById(id).orElseThrow().getLines().get(0).getModifiers()))
        .singleElement()
        .satisfies(m -> assertThat(m.getChoiceName()).isEqualTo("Cheese"));
    assertThat(inOwner(() -> orders.findByLocationIdAndOrderNumber(locationId, "MS-1")))
        .get()
        .extracting(Order::getId)
        .isEqualTo(id);
    assertThat(inOwner(() -> history.findByOrderIdOrderByChangedAtAscIdAsc(id, Limit.of(10))))
        .singleElement()
        .satisfies(change -> assertThat(change.getToStatus()).isEqualTo(OrderStatus.PENDING));
  }

  @Test
  void save_customerDeliveryOrder_keepsTheCustomerAndAddress() {
    UUID customer =
        inOwner(() -> users.save(new User("ana@example.com", HASH, "Ana", Role.CUSTOMER)).getId());

    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.customerDelivery(locationId, customer, colaId, "MS-2")))
                .getId());

    Order found = inOwner(() -> orders.findById(id).orElseThrow());
    assertThat(found.getCustomer()).isEqualTo(new OrderCustomer.SignedIn(customer));
    assertThat(found.getDeliveryAddress()).isPresent();
  }

  @Test
  void sameOrderNumber_twiceAtOneLocation_isRefused() {
    inOwner(() ->
        orders.save(
            Order.place(
                OrderFixtures.guestPickup(locationId, burgerId, colaId, cheeseId, "MS-1"))));

    assertThatThrownBy(() ->
            inOwner(() ->
                orders.save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, "MS-1")))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void totalThatDoesNotAddUp_isRefusedByTheDatabase() {
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(locationId, burgerId, colaId, cheeseId, "MS-1")))
                .getId());

    assertThatThrownBy(() ->
            jdbc.sql("update orders set total = total + 0.01 where id = :id")
                .param("id", id)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void otherTenant_cannotReadTheOrderOrUseTheLocation() {
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(locationId, burgerId, colaId, cheeseId, "MS-1")))
                .getId());

    assertThat(TwoTenants.as(tenants.other(), () -> orders.findById(id))).isEmpty();
    assertThatThrownBy(() ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    transaction.execute(status ->
                        orders.save(
                            Order.place(
                                OrderFixtures.guestPickup(
                                    locationId, burgerId, colaId, cheeseId, "MS-9"))))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void sequenceAndIdempotencyTables_acceptTheirRowsAndKeepThemUnique() {
    UUID tenant = tenants.owner().getId();
    jdbc.sql(
            "insert into order_number_sequences (id, tenant_id, location_id, last_issued_on)"
                + " values (:id, :t, :l, current_date)")
        .param("id", UUID.randomUUID())
        .param("t", tenant)
        .param("l", locationId)
        .update();
    long next =
        jdbc.sql(
                "update order_number_sequences set last_number = last_number + 1"
                    + " where tenant_id = :t and location_id = :l returning last_number")
            .param("t", tenant)
            .param("l", locationId)
            .query(Long.class)
            .single();
    assertThat(next).isEqualTo(1);

    String insertKey =
        "insert into idempotency_keys (id, tenant_id, caller, operation, idempotency_key,"
            + " request_hash, expires_at) values (:id, :t, 'user:1', 'CREATE_ORDER', 'k-1', :hash,"
            + " :expires)";
    jdbc.sql(insertKey)
        .param("id", UUID.randomUUID())
        .param("t", tenant)
        .param("hash", "a".repeat(64))
        .param("expires", java.sql.Timestamp.from(Instant.now().plusSeconds(3600)))
        .update();
    assertThatThrownBy(() ->
            jdbc.sql(insertKey)
                .param("id", UUID.randomUUID())
                .param("t", tenant)
                .param("hash", "b".repeat(64))
                .param("expires", java.sql.Timestamp.from(Instant.now().plusSeconds(3600)))
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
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
