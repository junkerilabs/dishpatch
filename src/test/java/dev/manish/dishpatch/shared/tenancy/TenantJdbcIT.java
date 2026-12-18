package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/** Runs {@link TenantJdbc} against two tenants' rows in the test-only tenancy_probes table. */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
// Scopes here are opened only to be closed, which javac's "try" lint reports.
@SuppressWarnings("try")
class TenantJdbcIT {

  private static final String NAMES =
      "select name from tenancy_probes where tenant_id = :tenantId order by name";

  @Autowired private TenantJdbc tenantJdbc;
  @Autowired private TenantRepository tenants;
  @Autowired private DataSource dataSource;
  @Autowired private EntityManager entityManager;

  private UUID pasta;
  private UUID tacos;

  @BeforeEach
  void setUp() {
    pasta = tenants.save(new Tenant("jdbc-pasta", "Pasta")).getId();
    tacos = tenants.save(new Tenant("jdbc-tacos", "Tacos")).getId();
    entityManager.flush();
    JdbcClient raw = JdbcClient.create(dataSource);
    for (Object[] row :
        List.of(
            new Object[] {pasta, "carbonara"},
            new Object[] {pasta, "lasagna"},
            new Object[] {tacos, "al pastor"})) {
      raw.sql("insert into tenancy_probes (id, tenant_id, name) values (:id, :tenantId, :name)")
          .param("id", UUID.randomUUID())
          .param("tenantId", row[0])
          .param("name", row[1])
          .update();
    }
  }

  @Test
  void query_returnsOnlyTheBoundTenantsRows() {
    try (TenantContext.Scope scope = TenantContext.open(pasta)) {
      assertThat(tenantJdbc.sql(NAMES).query(String.class).list())
          .containsExactly("carbonara", "lasagna");
    }
    try (TenantContext.Scope scope = TenantContext.open(tacos)) {
      assertThat(tenantJdbc.sql(NAMES).query(String.class).list()).containsExactly("al pastor");
    }
  }

  @Test
  void update_changesOnlyTheBoundTenantsRows() {
    try (TenantContext.Scope scope = TenantContext.open(tacos)) {
      int changed =
          tenantJdbc
              .sql("update tenancy_probes set name = :name where tenant_id = :tenantId")
              .param("name", "renamed")
              .update();
      assertThat(changed).isEqualTo(1);
    }
    try (TenantContext.Scope scope = TenantContext.open(pasta)) {
      assertThat(tenantJdbc.sql(NAMES).query(String.class).list())
          .containsExactly("carbonara", "lasagna");
    }
  }

  @Test
  void sqlWithoutTenantPredicate_isRefused() {
    try (TenantContext.Scope scope = TenantContext.open(pasta)) {
      assertThatThrownBy(() -> tenantJdbc.sql("select name from tenancy_probes"))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining(":tenantId");
      assertThatThrownBy(
              () -> tenantJdbc.sql("select name from tenancy_probes where :tenantId is not null"))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  @Test
  void noTenantBound_isRefused() {
    assertThatThrownBy(() -> tenantJdbc.sql(NAMES))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("No tenant is bound");
  }
}
