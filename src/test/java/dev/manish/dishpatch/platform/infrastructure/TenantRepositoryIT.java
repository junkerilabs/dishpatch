package dev.manish.dishpatch.platform.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.persistence.EntityManager;
import jakarta.persistence.OptimisticLockException;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps {@link Tenant} against the real schema. Each test runs in a transaction that is rolled back.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class TenantRepositoryIT {

  @Autowired private TenantRepository tenants;
  @Autowired private EntityManager entityManager;
  @Autowired private DataSource dataSource;

  @Test
  void save_newTenant_assignsTimeOrderedIdAndDatabaseDefaults() {
    Tenant tenant = tenants.save(new Tenant("pasta-place", "Pasta Place"));
    entityManager.flush();

    assertThat(tenant.getId()).isNotNull();
    assertThat(tenant.getId().version()).isEqualTo(7);
    assertThat(tenant.getCreatedAt()).isNotNull();
    assertThat(tenant.getUpdatedAt()).isNotNull();
    assertThat(tenant.getVersion()).isZero();
    assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
  }

  @Test
  void findBySlug_savedTenant_returnsIt() {
    Tenant saved = tenants.save(new Tenant("taco-stand", "Taco Stand"));
    entityManager.flush();
    entityManager.clear();

    Tenant found = tenants.findBySlug("taco-stand").orElseThrow();

    assertThat(found.getId()).isEqualTo(saved.getId());
    assertThat(found.getName()).isEqualTo("Taco Stand");
    assertThat(tenants.findById(saved.getId())).isPresent();
    assertThat(tenants.findBySlug("no-such-tenant")).isEmpty();
  }

  @Test
  void save_duplicateSlug_isRejected() {
    tenants.save(new Tenant("noodle-bar", "Noodle Bar"));
    entityManager.flush();
    tenants.save(new Tenant("noodle-bar", "Another Noodle Bar"));

    assertThatThrownBy(entityManager::flush)
        .isInstanceOf(org.hibernate.exception.ConstraintViolationException.class)
        .hasMessageContaining("uq_tenants_slug");
  }

  @Test
  void suspend_savedTenant_storesStatusAndRaisesVersion() {
    Tenant tenant = tenants.save(new Tenant("burger-hut", "Burger Hut"));
    entityManager.flush();

    tenant.suspend();
    entityManager.flush();
    entityManager.clear();

    Tenant reloaded = tenants.findBySlug("burger-hut").orElseThrow();
    assertThat(reloaded.getStatus()).isEqualTo(TenantStatus.SUSPENDED);
    assertThat(reloaded.getVersion()).isEqualTo(1);
    String stored =
        JdbcClient.create(dataSource)
            .sql("select status from tenants where id = :id")
            .param("id", reloaded.getId())
            .query(String.class)
            .single();
    assertThat(stored).isEqualTo("SUSPENDED");
  }

  @Test
  void save_staleVersion_isRejected() {
    Tenant tenant = tenants.save(new Tenant("curry-house", "Curry House"));
    entityManager.flush();
    JdbcClient.create(dataSource)
        .sql("update tenants set version = version + 1 where id = :id")
        .param("id", tenant.getId())
        .update();

    tenant.suspend();

    assertThatThrownBy(entityManager::flush).isInstanceOf(OptimisticLockException.class);
  }

  @Test
  void insert_lowercaseStatus_isRejectedAfterTheRename() {
    assertThatThrownBy(() ->
            JdbcClient.create(dataSource)
                .sql(
                    """
                    insert into tenants (id, slug, name, status)
                    values (gen_random_uuid(), 'old-spelling', 'Old spelling', 'active')
                    """)
                .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ck_tenants_status");
  }
}
