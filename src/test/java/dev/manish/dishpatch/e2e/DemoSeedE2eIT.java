package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.identity.application.DemoUserSeed;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.application.DemoLocationSeed;
import dev.manish.dishpatch.menu.application.DemoMenuSeed;
import dev.manish.dishpatch.platform.application.DemoTenantSeed;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.seed.DemoSeed;
import dev.manish.dishpatch.shared.seed.DemoSeedConfiguration;
import dev.manish.dishpatch.shared.seed.DemoSeedStep;
import dev.manish.dishpatch.shared.seed.DemoSeeder;
import java.time.DayOfWeek;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The {@code seed} profile's demo data (KAN-27): one tenant, location, menu and a user per role,
 * made once however often it runs, refused under {@code prod}, and the users sign in over the real
 * API with the seed password.
 */
@ActiveProfiles(DemoSeedConfiguration.PROFILE)
class DemoSeedE2eIT extends ApiE2eTest {

  // The startup run would check the password before the leaked-password check is stubbed; the
  // tests run the seeder themselves instead.
  @MockitoBean(name = "demoSeedRunner")
  ApplicationRunner seedAtStartup;

  @Autowired private DemoSeeder seeder;
  @Autowired private ObjectProvider<DemoSeedStep> steps;
  @Autowired private TenantRepository tenants;
  @Autowired private DataSource dataSource;

  @DynamicPropertySource
  static void seedPassword(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.seed.password", () -> PASSWORD);
  }

  @BeforeEach
  void seed() {
    seeder.seed();
  }

  @Test
  void seed_makesTheTenantLocationMenuAndOneUserPerRole() {
    UUID tenantId = tenants.findBySlug(DemoTenantSeed.SLUG).orElseThrow().getId();

    assertThat(
            jdbc()
                .sql("select slug from locations where tenant_id = :tenant")
                .param("tenant", tenantId)
                .query(String.class)
                .list())
        .containsExactly(DemoLocationSeed.SLUG);
    assertThat(
            jdbc()
                .sql(
                    """
                    select h.day_of_week, h.opens_at, h.closes_at from location_hours h
                    join locations l on l.id = h.location_id
                    where h.tenant_id = :tenant and l.slug = :slug
                    """)
                .param("tenant", tenantId)
                .param("slug", DemoLocationSeed.SLUG)
                .query((row, n) ->
                    "%s %s-%s"
                        .formatted(
                            row.getString("day_of_week"),
                            row.getTime("opens_at").toLocalTime(),
                            row.getTime("closes_at").toLocalTime()))
                .list())
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(DayOfWeek.values()).map(day -> "%s 09:00-22:00".formatted(day)).toList());
    assertThat(
            jdbc()
                .sql(
                    """
                    select u.email, r.role from users u join user_roles r on r.user_id = u.id
                    where u.tenant_id = :tenant
                    """)
                .param("tenant", tenantId)
                .query((row, n) -> Map.entry(row.getString("email"), row.getString("role")))
                .list())
        .containsExactlyInAnyOrderElementsOf(
            DemoUserSeed.USERS.stream()
                .map(user -> Map.entry(user.email(), user.role().name()))
                .toList());
    assertThat(
            jdbc()
                .sql(
                    """
                    select u.email from user_locations ul join users u on u.id = ul.user_id
                    join locations l on l.id = ul.location_id
                    where ul.tenant_id = :tenant and l.slug = :slug
                    """)
                .param("tenant", tenantId)
                .param("slug", DemoLocationSeed.SLUG)
                .query(String.class)
                .list())
        .containsExactlyInAnyOrderElementsOf(emailsOf(Role.MANAGER, Role.STAFF));
    assertThat(
            jdbc()
                .sql(
                    """
                    select i.name, i.price from menu_items i
                    join locations l on l.id = i.location_id
                    where i.tenant_id = :tenant and l.slug = :slug
                    """)
                .param("tenant", tenantId)
                .param("slug", DemoLocationSeed.SLUG)
                .query((row, n) -> Map.entry(row.getString("name"), row.getBigDecimal("price")))
                .list())
        .containsExactlyInAnyOrderElementsOf(
            DemoMenuSeed.MENU.stream()
                .flatMap(category -> category.items().stream())
                .map(item -> Map.entry(item.name(), item.price()))
                .toList());
  }

  @Test
  void seed_runAgain_changesNothing() {
    Map<String, Long> before = rowCounts();

    DemoSeed again = seeder.seed();

    assertThat(rowCounts()).isEqualTo(before);
    assertThat(again.tenantId())
        .isEqualTo(tenants.findBySlug(DemoTenantSeed.SLUG).orElseThrow().getId());
  }

  @Test
  void seed_withTheProdProfile_isRefusedBeforeAnyStep() {
    Map<String, Long> before = rowCounts();
    MockEnvironment prod = new MockEnvironment();
    prod.setActiveProfiles("prod", DemoSeedConfiguration.PROFILE);
    DemoSeeder underProd = new DemoSeeder(steps.orderedStream().toList(), prod);

    assertThatIllegalStateException().isThrownBy(underProd::seed).withMessageContaining("prod");
    assertThat(rowCounts()).isEqualTo(before);
  }

  @Test
  void seededUsers_signInOverTheApi_withTheSeedPassword() {
    Tenant demo = tenants.findBySlug(DemoTenantSeed.SLUG).orElseThrow();

    for (DemoUserSeed.DemoUser user : DemoUserSeed.USERS) {
      assertThat(browser(demo).signIn(user.email(), PASSWORD)).as(user.email()).isNotBlank();
    }
  }

  private Map<String, Long> rowCounts() {
    UUID tenantId = tenants.findBySlug(DemoTenantSeed.SLUG).orElseThrow().getId();
    return Map.of(
        "tenants", count("select count(*) from tenants where slug = :tenant", DemoTenantSeed.SLUG),
        "locations", count("select count(*) from locations where tenant_id = :tenant", tenantId),
        "users", count("select count(*) from users where tenant_id = :tenant", tenantId),
        "user_roles", count("select count(*) from user_roles where tenant_id = :tenant", tenantId),
        "user_locations",
            count("select count(*) from user_locations where tenant_id = :tenant", tenantId),
        "menu_categories",
            count("select count(*) from menu_categories where tenant_id = :tenant", tenantId),
        "menu_items", count("select count(*) from menu_items where tenant_id = :tenant", tenantId));
  }

  private long count(String sql, Object tenant) {
    return jdbc().sql(sql).param("tenant", tenant).query(Long.class).single();
  }

  private static List<String> emailsOf(Role... roles) {
    List<Role> wanted = List.of(roles);
    return DemoUserSeed.USERS.stream()
        .filter(user -> wanted.contains(user.role()))
        .map(DemoUserSeed.DemoUser::email)
        .toList();
  }

  private JdbcClient jdbc() {
    return JdbcClient.create(dataSource);
  }
}
