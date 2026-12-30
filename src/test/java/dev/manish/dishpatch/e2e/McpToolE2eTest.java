package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A restaurant with three locations, and the assistants its people let in, to test tools with. */
abstract class McpToolE2eTest extends ApiE2eTest {

  /** Who orders in this restaurant; nothing of theirs but the name may reach an assistant. */
  static final String GUEST = "Ana";

  static final String GUEST_PHONE = "+12125550123";

  @Autowired StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  JdbcClient jdbc;
  Tenant tenant;
  ApiSession owner;
  Assistant ownersAssistant;
  UUID downtown;
  UUID airport;
  UUID harbor;

  @BeforeEach
  void openRestaurant() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    downtown = location("Downtown");
    airport = location("Airport");
    harbor = location("Harbor");
    owner = signedIn(tenant, Role.OWNER);
    Assistant.allow(owner);
    ownersAssistant = Assistant.connect(client, owner);
  }

  /** An assistant of a new manager of these locations. */
  Assistant managersAssistant(UUID... locations) {
    return Assistant.connect(client, manager(locations));
  }

  ApiSession manager(UUID... locations) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, Role.MANAGER).getId();
    for (UUID location : locations) {
      TestStaff.assign(jdbc, tenant.getId(), id, location);
    }
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    return manager;
  }

  ApiSession signedIn(Tenant restaurant, Role role) {
    String email = newEmail();
    saveUser(restaurant, email, role);
    ApiSession session = browser(restaurant);
    session.signIn(email, PASSWORD);
    return session;
  }

  /** A location in Chicago that sells in dollars. */
  final UUID location(String name) {
    UUID id = TestLocations.insert(jdbc, tenant.getId());
    jdbc.sql("update locations set name = :name where id = :id")
        .param("name", name)
        .param("id", id)
        .update();
    return id;
  }

  /**
   * A guest's paid pickup order of two burgers with cheese and a cola, with notes.
   *
   * @param location where
   * @param number its number
   * @param at when it was placed
   * @return its id
   */
  UUID order(UUID location, String number, String at) {
    UUID coupon = OrderFixtures.coupon(jdbc, tenant.getId());
    UUID id =
        stripeOrders.save(
            tenant,
            cola -> {
              OrderMenu menu = stripeOrders.menus().get(tenant.getId());
              return OrderFixtures.guestPickup(
                  location, menu.burgerId(), cola, menu.cheeseId(), number, coupon);
            });
    jdbc.sql("update orders set placed_at = :at where id = :id")
        .param("at", Timestamp.from(Instant.parse(at)))
        .param("id", id)
        .update();
    stripeOrders.paid(tenant, id, "pi_%s".formatted(TestData.hex(24).toLowerCase(Locale.ROOT)));
    return id;
  }

  /** What the admin's own API answers. */
  static JsonNode admin(ApiSession person, String path) {
    return JsonMapper.shared()
        .readTree(
            person.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody());
  }

  /** One text field of every entry of a list. */
  static List<String> each(JsonNode list, String field) {
    return list.values().stream().map(entry -> entry.path(field).asString()).toList();
  }

  /** What a tool can't be asked without. */
  static Map<String, Object> needed(JsonNode tool) {
    Map<String, Object> known =
        Map.of("orderNumber", "DL-1", "words", "cola", "code", "SAVE2", "location", "Downtown");
    return tool.path("inputSchema").path("required").values().stream()
        .map(JsonNode::asString)
        .collect(Collectors.toMap(name -> name, known::get));
  }
}
