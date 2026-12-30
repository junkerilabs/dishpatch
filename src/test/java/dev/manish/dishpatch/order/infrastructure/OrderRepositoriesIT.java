package dev.manish.dishpatch.order.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderQueries;
import dev.manish.dishpatch.order.application.OrderViewer;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.support.BackgroundTasks;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
          "order_number_sequences",
          "order_status_history",
          "order_item_modifiers",
          "order_items",
          "orders",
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

  @Autowired private OrderRepository orders;
  @Autowired private OrderQueries queries;
  @Autowired private EntityManagerFactory entityManagerFactory;
  @Autowired private OrderStatusChangeRepository history;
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
  private UUID couponId;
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
    couponId = OrderFixtures.saveCoupon(jdbc, tenants.owner().getId());
    inOwner(() -> {
      locationId = locations.save(location()).getId();
      OrderMenu menu = OrderMenu.save(categories, items, groups);
      burgerId = menu.burgerId();
      colaId = menu.colaId();
      cheeseId = menu.cheeseId();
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
  void upcomingOrders_areTheOnesTheKitchenHasNotStarted_soonestFirst() {
    UUID customer =
        inOwner(() -> users.save(new User(TestData.email(), HASH, "Ana", Role.CUSTOMER)).getId());
    Instant wanted = OrderFixtures.PLACED_AT.plusSeconds(86_400);
    final UUID later = cash(customer, "UP-1", wanted.plusSeconds(3600), OrderStatus.PENDING);
    final UUID sooner = cash(customer, "UP-2", wanted, OrderStatus.CONFIRMED);
    cash(customer, "UP-3", wanted, OrderStatus.PREPARING);
    cash(customer, "UP-4", wanted, OrderStatus.CANCELLED);
    inOwner(() ->
        orders.save(
            Order.place(
                OrderFixtures.scheduled(
                    OrderFixtures.customerPickupPaidOnline(locationId, customer, colaId, "UP-5"),
                    wanted,
                    wanted))));
    inOwner(() ->
        orders.save(
            Order.place(OrderFixtures.customerDelivery(locationId, customer, colaId, "UP-6"))));

    assertThat(upcoming(true, Set.of(), Instant.EPOCH, new UUID(0, 0)))
        .containsExactly(sooner, later);
    assertThat(upcoming(false, Set.of(locationId), wanted, sooner)).containsExactly(later);
    assertThat(upcoming(false, Set.of(UUID.randomUUID()), Instant.EPOCH, new UUID(0, 0))).isEmpty();
    assertThat(upcoming(false, Set.of(), Instant.EPOCH, new UUID(0, 0))).isEmpty();
  }

  private List<UUID> upcoming(boolean everyLocation, Set<UUID> at, Instant after, UUID afterId) {
    return inOwner(() ->
        orders.findUpcoming(everyLocation, at, after, afterId, Limit.of(10)).stream()
            .map(Order::getId)
            .toList());
  }

  private UUID cash(UUID customer, String number, Instant wanted, OrderStatus status) {
    return inOwner(() -> {
      Order order =
          Order.place(
              OrderFixtures.scheduled(
                  OrderFixtures.customerDelivery(locationId, customer, colaId, number),
                  wanted,
                  wanted.minusSeconds(1800)));
      if (status != OrderStatus.PENDING) {
        order.moveTo(status);
      }
      return orders.save(order).getId();
    });
  }

  @Test
  void list_readsEveryOrdersItems_withoutOneQueryPerOrder() {
    int placed = 5;
    inOwner(() -> {
      for (int i = 1; i <= placed; i++) {
        orders.save(
            Order.place(
                OrderFixtures.guestPickup(
                    locationId, burgerId, colaId, cheeseId, "MS-%d".formatted(i), couponId)));
      }
      return null;
    });
    Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
    statistics.setStatisticsEnabled(true);
    statistics.clear();

    OrderQueries.OrderPage page;
    long statements;
    try {
      page =
          inOwner(() ->
              queries.list(
                  new OrderViewer.Staff(StaffMember.owner(UUID.randomUUID())),
                  new OrderQueries.Filter(
                      Optional.empty(),
                      Set.of(OrderStatus.PENDING, OrderStatus.CONFIRMED),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty(),
                      Optional.empty(),
                      false,
                      Optional.empty()),
                  Optional.empty(),
                  20));
      statements = statistics.getPrepareStatementCount();
    } finally {
      statistics.setStatisticsEnabled(false);
    }

    // One query for the orders, one for their lines and one for the lines' modifiers. Reading each
    // order and line on its own would take 16; the slack is for scheduled jobs of the same context.
    assertThat(statements).isBetween(3L, 9L);
    assertThat(page.orders())
        .hasSize(placed)
        .allSatisfy(order -> {
          assertThat(order.lines()).hasSize(2);
          assertThat(order.lines().getFirst().modifiers()).hasSize(1);
        });
  }

  @Test
  void search_findsGuestsByNameEmailAndPhone_partsForOwnersOnly() {
    inOwner(() ->
        orders.save(
            Order.place(
                OrderFixtures.guestPickup(
                    locationId, burgerId, colaId, cheeseId, "MS-1", couponId))));
    String email = OrderFixtures.GUEST_EMAIL;
    String mailbox = email.substring(0, email.indexOf('@'));
    StaffMember owner = StaffMember.owner(UUID.randomUUID());
    StaffMember staff = StaffMember.at(UUID.randomUUID(), Set.of(locationId));

    for (String typed : List.of("ms-1", "AN", mailbox, "555-0123")) {
      assertThat(found(owner, typed)).as(typed).isEqualTo(1);
    }
    for (String typed : List.of("ms-1", "AN", email, "(212) 555-0123")) {
      assertThat(found(staff, typed)).as(typed).isEqualTo(1);
    }
    for (String typed : List.of(mailbox, "555-0123", "%", "ms_1")) {
      assertThat(found(staff, typed)).as(typed).isZero();
    }
  }

  private long found(StaffMember viewer, String typed) {
    OrderQueries.Filter filter =
        new OrderQueries.Filter(
            Optional.empty(),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            false,
            Optional.of(typed));
    Map<OrderStatus, Long> counts =
        inOwner(() -> queries.countByStatus(new OrderViewer.Staff(viewer), filter));
    return counts.values().stream().mapToLong(Long::longValue).sum();
  }

  @Test
  void save_guestOrder_roundTripsWithLinesModifiersAndHistory() {
    NewOrder placed =
        OrderFixtures.guestPickup(locationId, burgerId, colaId, cheeseId, "MS-1", couponId);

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
        inOwner(() -> users.save(new User(TestData.email(), HASH, "Ana", Role.CUSTOMER)).getId());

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
  void save_tillOrder_keepsItsChannelAndWhoTookIt() {
    UUID staff =
        inOwner(() -> users.save(new User(TestData.email(), HASH, "Sam", Role.STAFF)).getId());
    OrderSource till = new OrderSource(OrderChannel.TILL, Optional.of(staff), Optional.empty());

    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.from(
                            OrderFixtures.guestPickup(
                                locationId, burgerId, colaId, cheeseId, "MS-1", couponId),
                            till)))
                .getId());

    assertThat(inOwner(() -> orders.findById(id).orElseThrow()).getSource()).isEqualTo(till);
  }

  @Test
  void channel_ofAnOrderWrittenWithoutOne_isTheWebsite_whichNoStaffTake() {
    UUID staff =
        inOwner(() -> users.save(new User(TestData.email(), HASH, "Sam", Role.STAFF)).getId());
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, "MS-1", couponId)))
                .getId());

    assertThat(
            jdbc.sql(
                    "select column_default from information_schema.columns"
                        + " where table_name = 'orders' and column_name = 'channel'")
                .query(String.class)
                .single())
        .contains("WEBSITE");
    assertThatThrownBy(() ->
            jdbc.sql("update orders set taken_by = :staff where id = :id")
                .param("staff", staff)
                .param("id", id)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void sameOrderNumber_twiceAtOneLocation_isRefused() {
    inOwner(() ->
        orders.save(
            Order.place(
                OrderFixtures.guestPickup(
                    locationId, burgerId, colaId, cheeseId, "MS-1", couponId))));

    assertThatThrownBy(() ->
            inOwner(() ->
                orders.save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, "MS-1", couponId)))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void totalThatDoesNotAddUp_isRefusedByTheDatabase() {
    UUID id =
        inOwner(() ->
            orders
                .save(
                    Order.place(
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, "MS-1", couponId)))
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
                        OrderFixtures.guestPickup(
                            locationId, burgerId, colaId, cheeseId, "MS-1", couponId)))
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
                                    locationId, burgerId, colaId, cheeseId, "MS-9", couponId))))))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void sequenceTable_countsPerLocation() {
    UUID tenant = tenants.owner().getId();
    jdbc.sql(
            """
            insert into order_number_sequences (id, tenant_id, location_id, last_issued_on)
            values (:id, :t, :l, current_date)\
            """)
        .param("id", UUID.randomUUID())
        .param("t", tenant)
        .param("l", locationId)
        .update();
    long next =
        jdbc.sql(
                """
                update order_number_sequences set last_number = last_number + 1
                where tenant_id = :t and location_id = :l returning last_number\
                """)
            .param("t", tenant)
            .param("l", locationId)
            .query(Long.class)
            .single();
    assertThat(next).isEqualTo(1);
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
