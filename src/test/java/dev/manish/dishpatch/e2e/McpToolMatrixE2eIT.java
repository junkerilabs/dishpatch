package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestLocations;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import tools.jackson.databind.JsonNode;

/**
 * Every tool, asked by everyone who could try (KAN-401). A tool that isn't in {@link #TOOLS} fails
 * the build, so none is added without saying who may use it.
 */
class McpToolMatrixE2eIT extends McpToolE2eTest {

  private enum For {
    /** Owners, and managers for their own locations. */
    OWNERS_AND_MANAGERS,
    OWNERS
  }

  private static final Map<String, For> TOOLS =
      Map.ofEntries(
          Map.entry("dishpatch_get_restaurant", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_get_location", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_get_sales_summary", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_orders", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_upcoming_orders", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_get_order", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_get_menu", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_search_menu_items", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_printers", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_payouts", For.OWNERS),
          Map.entry("dishpatch_list_refunds", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_disputes", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_reviews", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_reservations", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_guests", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_get_loyalty_stats", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_reward_redemptions", For.OWNERS_AND_MANAGERS),
          Map.entry("dishpatch_list_coupons", For.OWNERS),
          Map.entry("dishpatch_get_coupon_stats", For.OWNERS),
          Map.entry("dishpatch_list_activity", For.OWNERS));

  private static final String OWNERS_ONLY =
      "Only an owner of the restaurant can read this, and this chat was connected by a manager.";

  /** What the restaurant has that no other may hear of. */
  private static final List<String> ITS_OWN =
      List.of("Downtown", "Airport", "Harbor", "DL-1", "DT-1", "SAVE2", "Free chai", "momo");

  @Autowired private SchemaOwner schemaOwner;
  @Autowired private TenantConditions conditions;

  private GuestRecords guest;
  private Tenant other;
  private ApiSession othersOwner;
  private Assistant othersAssistant;

  @BeforeEach
  void openSecondRestaurant() {
    guest = GuestRecords.save(this, tenant, downtown);
    order(downtown, "DT-1", "2026-03-14T17:00:00Z");
    other = newTenant();
    UUID uptown = TestLocations.insert(jdbc, other.getId());
    jdbc.sql("update locations set name = 'Uptown' where id = ?").param(uptown).update();
    othersOwner = signedIn(other, Role.OWNER);
    Assistant.allow(othersOwner);
    othersAssistant = Assistant.connect(client, othersOwner);
  }

  @AfterEach
  void putTheConditionsBack() {
    conditions.keep();
  }

  @Test
  void everyToolIsListedHere_andOnlyReads() {
    JsonNode tools = ownersAssistant.tools();

    assertThat(each(tools, "name")).containsExactlyInAnyOrderElementsOf(TOOLS.keySet());
    for (JsonNode tool : tools) {
      JsonNode hints = tool.path("annotations");
      assertThat(hints.path("readOnlyHint").asBoolean()).as("%s", tool.path("name")).isTrue();
      assertThat(hints.path("destructiveHint").asBoolean(true)).isFalse();
    }
  }

  @Test
  void ownersAndManagers_getWhatTheirRoleAllows() {
    Assistant managers = managersAssistant(airport);

    for (JsonNode tool : ownersAssistant.tools()) {
      String name = tool.path("name").asString();
      JsonNode forOwner = ownersAssistant.call(name, needed(tool));
      String forManager = managers.call(name, neededAt(tool, "Airport")).toString();

      assertThat(forOwner.path("isError").asBoolean())
          .as("%s for the owner: %s", name, forOwner)
          .isFalse();
      if (TOOLS.get(name) == For.OWNERS) {
        assertThat(forManager).as(name).contains(OWNERS_ONLY);
      } else {
        assertThat(forManager)
            .as("%s for a manager of another location", name)
            .doesNotContain(OWNERS_ONLY, "Downtown", "Harbor")
            .doesNotContain("\"DL-1\"", "\"DT-1\"");
      }
      assertThat(forOwner.toString()).as(name).doesNotContain(guest.neverTold());
      assertThat(forManager).as(name).doesNotContain(guest.neverTold());
    }
  }

  @Test
  void anyOtherToken_getsNothingFromAnyTool() {
    List<String> tokens =
        List.of(
            owner.accessToken(),
            signedIn(tenant, Role.MANAGER).accessToken(),
            signedIn(tenant, Role.STAFF).accessToken(),
            signedIn(tenant, Role.CUSTOMER).accessToken(),
            inside(tenant, OperatorRole.ADMIN).accessToken());

    for (String name : TOOLS.keySet()) {
      for (String token : tokens) {
        Assistant.withToken(client, token)
            .send("tools/call", Map.of("name", name, "arguments", Map.of()))
            .expectStatus()
            .isUnauthorized();
      }
    }
    for (Role role : List.of(Role.STAFF, Role.CUSTOMER)) {
      signedIn(tenant, role)
          .post("/api/v1/admin/program-requests/approval", Map.of("query", "client_id=any"))
          .expectStatus()
          .isForbidden();
    }
  }

  @Test
  void secondRestaurant_getsNothingOfTheFirst_whateverItNames() {
    for (JsonNode tool : ownersAssistant.tools()) {
      String name = tool.path("name").asString();
      Map<String, Object> asked = needed(tool);
      // One for each tool, since all these questions are more than one may ask in a minute.
      Assistant others = Assistant.connect(client, othersOwner);

      assertThat(others.call(name, needed(tool)).toString())
          .as(name)
          .doesNotContain(guest.neverTold())
          .doesNotContain(tenant.getName());
      for (Map.Entry<String, List<String>> named :
          Map.of(
                  "location", List.of("Downtown", downtown.toString()),
                  "orderNumber", List.of("DL-1", guest.order().toString()),
                  "code", List.of("SAVE2"))
              .entrySet()) {
        if (tool.path("inputSchema").path("properties").has(named.getKey())) {
          asked.put(named.getKey(), "Nowhere-9");
          String unknown = others.askInVain(name, asked);
          for (String theirs : named.getValue()) {
            asked.put(named.getKey(), theirs);
            assertThat(others.askInVain(name, asked).replace(theirs, "Nowhere-9"))
                .as("%s of %s %s", name, named.getKey(), theirs)
                .isEqualTo(unknown);
          }
        }
      }
    }
  }

  /**
   * Every condition on the restaurant is made to let all rows through, so only the policies are
   * left.
   */
  @Test
  void withoutTheApplicationsOwnFilter_theDatabaseStillHoldsTheOtherRestaurantBack() {
    JsonNode tools = othersAssistant.tools();
    conditions.drop();

    for (JsonNode tool : tools) {
      String name = tool.path("name").asString();
      final int before = conditions.dropped();

      String told = othersAssistant.call(name, needed(tool)).toString();

      assertThat(conditions.dropped())
          .as("%s asked without conditions", name)
          .isGreaterThan(before);
      assertThat(told).as(name).doesNotContain(guest.neverTold());
      assertThat(told.replace("Uptown", "")).as(name).doesNotContain(ITS_OWN);
    }
  }

  /** A manager's refused question is an entry in the audit log too, as anywhere else. */
  @Test
  void everyToolTogether_changesNothingButTheRecordOfTheCalls() {
    Assistant managers = managersAssistant(airport);
    JsonNode tools = ownersAssistant.tools();
    final Map<String, String> before = contents();

    tools.forEach(tool -> ownersAssistant.call(tool.path("name").asString(), needed(tool)));
    final Map<String, String> afterOwners = contents();
    tools.forEach(tool -> managers.call(tool.path("name").asString(), needed(tool)));

    assertThat(before).hasSizeGreaterThan(50);
    assertThat(changed(before, afterOwners)).containsExactly("program_calls");
    assertThat(changed(before, contents())).containsExactly("audit_events", "program_calls");
  }

  private static List<String> changed(Map<String, String> before, Map<String, String> after) {
    return after.entrySet().stream()
        .filter(table -> !table.getValue().equals(before.get(table.getKey())))
        .map(Map.Entry::getKey)
        .toList();
  }

  /** What every table holds of the restaurant, versions and times of change included. */
  private Map<String, String> contents() {
    JdbcClient all = schemaOwner.jdbc();
    Map<String, String> contents = new TreeMap<>();
    all.sql(
            """
            select c.table_name
              from information_schema.columns c
              join information_schema.tables t
                on t.table_schema = c.table_schema and t.table_name = c.table_name
             where c.table_schema = 'public' and c.column_name = 'tenant_id'
               and t.table_type = 'BASE TABLE'
            """)
        .query(String.class)
        .list()
        .forEach(table ->
            contents.put(
                table,
                all.sql(
                        """
                        select count(*) || ' ' || coalesce(md5(string_agg(row_text, '' \
                        order by row_text)), '')
                          from (select cast(r as text) as row_text from %s r
                                 where tenant_id = :tenant) rows_of_tenant
                        """
                            .formatted(table))
                    .param("tenant", tenant.getId())
                    .query(String.class)
                    .single()));
    return contents;
  }

  /** What a tool can't be asked without, about one location where it takes one. */
  private static Map<String, Object> neededAt(JsonNode tool, String location) {
    Map<String, Object> arguments = needed(tool);
    if (tool.path("inputSchema").path("properties").has("location")) {
      arguments.put("location", location);
    }
    return arguments;
  }

  /** Lets a test take the restaurant's condition out of the SQL the application sends. */
  static final class TenantConditions extends DelegatingDataSource {

    private static final Pattern CONDITION =
        Pattern.compile("(?i)(?:\\w+\\.)?tenant_id\\s*=\\s*\\?");

    private final AtomicInteger dropped = new AtomicInteger();
    private volatile boolean dropping;

    TenantConditions(DataSource tenants) {
      super(tenants);
    }

    void drop() {
      dropping = true;
    }

    void keep() {
      dropping = false;
    }

    int dropped() {
      return dropped.get();
    }

    @Override
    public Connection getConnection() throws SQLException {
      Connection connection = super.getConnection();
      return dropping
          ? (Connection)
              Proxy.newProxyInstance(
                  getClass().getClassLoader(),
                  new Class<?>[] {Connection.class},
                  (proxy, method, arguments) -> {
                    if ("prepareStatement".equals(method.getName())) {
                      arguments[0] = withoutCondition((String) arguments[0]);
                    }
                    try {
                      return method.invoke(connection, arguments);
                    } catch (InvocationTargetException failed) {
                      throw failed.getCause();
                    }
                  })
          : connection;
    }

    /** The value is still sent, and makes no difference. */
    private String withoutCondition(String sql) {
      return sql.stripLeading().regionMatches(true, 0, "insert", 0, 6)
          ? sql
          : CONDITION
              .matcher(sql)
              .replaceAll(found -> {
                dropped.incrementAndGet();
                return "(%s or true)".formatted(found.group());
              });
    }
  }

  /** Puts {@link TenantConditions} between the application and its database. */
  @TestConfiguration(proxyBeanMethods = false)
  static class Conditions {

    @Bean
    static BeanPostProcessor tenantConditions() {
      return new BeanPostProcessor() {
        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
          return "dataSource".equals(name) ? new TenantConditions((DataSource) bean) : bean;
        }
      };
    }
  }
}
