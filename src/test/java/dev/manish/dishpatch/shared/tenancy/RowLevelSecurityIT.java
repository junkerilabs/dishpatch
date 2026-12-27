package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.sql.SQLException;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The database's own guard on tenant isolation (KAN-181): SQL that forgets the tenant, which
 * neither Hibernate nor {@link TenantJdbc} would let through, still reaches one tenant's rows only.
 */
@SpringBootTest(properties = "DATABASE_POOL_MAX_SIZE=1")
@Import(PostgresContainerConfiguration.class)
class RowLevelSecurityIT {

  private static final String NAMES_OF_BOTH =
      "select count(*) from menu_categories where name = :name";

  @Autowired private DataSource dataSource;
  @Autowired private JdbcConnectionDetails applicationLogin;

  private JdbcClient jdbc;
  private UUID mine;
  private UUID theirs;
  private String name;

  @BeforeEach
  void addCategoryToTwoTenants() {
    jdbc = JdbcClient.create(dataSource);
    name = "rls-%s".formatted(TestData.hex(8));
    mine = tenantWithCategory();
    theirs = tenantWithCategory();
  }

  @Test
  void queryWithoutTenantCondition_readsOnlyTheBoundTenant() {
    assertThat(as(mine, this::categories)).isEqualTo(1);
    assertThat(as(theirs, this::categories)).isEqualTo(1);
  }

  @Test
  void updateWithoutTenantCondition_changesOnlyTheBoundTenant() {
    assertThat(
            as(
                mine,
                () ->
                    jdbc.sql("update menu_categories set description = 'x' where name = :name")
                        .param("name", name)
                        .update()))
        .isEqualTo(1);
    assertThat(
            jdbc.sql(
                    """
                    select tenant_id from menu_categories
                     where name = :name and description = 'x'
                    """)
                .param("name", name)
                .query(UUID.class)
                .single())
        .isEqualTo(mine);
  }

  @Test
  void insertForAnotherTenant_isRefused() {
    assertThatThrownBy(() -> as(mine, () -> addCategory(theirs)))
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class, refused -> assertThat(refused.getSQLState()).isEqualTo("42501"));
  }

  @Test
  void publishedView_showsOnlyTheBoundTenant() {
    String email = TestData.email();
    addUser(mine, email);
    addUser(theirs, email);

    assertThat(as(mine, () -> usersInDirectory(email))).isEqualTo(1);
    assertThat(usersInDirectory(email)).isEqualTo(2);
  }

  /** The pool holds one connection here, so each call reuses the one before it. */
  @Test
  void connectionUsedForOneTenant_carriesNothingToTheNextUse() {
    as(mine, this::categories);

    assertThat(categories()).as("work for no tenant spans them all").isEqualTo(2);
    assertThat(
            as(
                theirs,
                () ->
                    jdbc.sql("select tenant_id from menu_categories where name = :name")
                        .param("name", name)
                        .query(UUID.class)
                        .single()))
        .isEqualTo(theirs);
  }

  /** What a release from before the policies does after a rollback: it never names a tenant. */
  @Test
  void loginThatNeverNamesTenant_isNotLockedOut() {
    JdbcClient previousRelease =
        JdbcClient.create(
            new DriverManagerDataSource(
                applicationLogin.getJdbcUrl(),
                applicationLogin.getUsername(),
                applicationLogin.getPassword()));

    assertThat(previousRelease.sql(NAMES_OF_BOTH).param("name", name).query(Integer.class).single())
        .isEqualTo(2);
  }

  @SuppressWarnings("try")
  private static <T> T as(UUID tenantId, Supplier<T> work) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return work.get();
    }
  }

  private int categories() {
    return jdbc.sql(NAMES_OF_BOTH).param("name", name).query(Integer.class).single();
  }

  private int usersInDirectory(String email) {
    return jdbc.sql("select count(*) from identity_user_directory where email = :email")
        .param("email", email)
        .query(Integer.class)
        .single();
  }

  private UUID tenantWithCategory() {
    UUID tenantId = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, 'Row-level security')")
        .param("id", tenantId)
        .param("slug", "rls-%s".formatted(tenantId))
        .update();
    addCategory(tenantId);
    return tenantId;
  }

  private int addCategory(UUID tenantId) {
    return jdbc.sql(
            """
            insert into menu_categories (id, tenant_id, name, sort_order)
            values (:id, :tenant, :name, 0)
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenantId)
        .param("name", name)
        .update();
  }

  private void addUser(UUID tenantId, String email) {
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, name, password_hash)
            values (:id, :tenant, :email, 'Ana', 'none')
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenantId)
        .param("email", email)
        .update();
  }
}
