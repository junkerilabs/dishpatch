package dev.manish.dishpatch.shared.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import jakarta.persistence.EntityManager;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proves tenant isolation on the test-only {@link TenancyProbe} entity: Hibernate filters and
 * stamps by the bound tenant, and repositories refuse to run without one. Tests commit, as
 * application code does, and remove their tenants afterwards; the probes go with them by cascade.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
// Scopes here are opened only to be closed, which javac's "try" lint reports.
@SuppressWarnings("try")
class TenantIsolationIT {

  @Autowired private TenancyProbeRepository probes;
  @Autowired private TenantRepository tenants;
  @Autowired private EntityManager entityManager;
  @Autowired private TransactionTemplate transaction;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private UUID pasta;
  private UUID tacos;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    pasta = transaction.execute(s -> tenants.save(new Tenant("iso-pasta", "Pasta")).getId());
    tacos = transaction.execute(s -> tenants.save(new Tenant("iso-tacos", "Tacos")).getId());
  }

  @AfterEach
  void tearDown() {
    schemaOwner.jdbc().sql("delete from tenants where slug in ('iso-pasta', 'iso-tacos')").update();
  }

  private UUID saveAs(UUID tenantId, String name) {
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      return transaction.execute(s -> probes.save(new TenancyProbe(name)).getId());
    }
  }

  @Test
  void save_stampsTheBoundTenant() {
    UUID id = saveAs(pasta, "carbonara");

    UUID stored =
        jdbc.sql("select tenant_id from tenancy_probes where id = :id")
            .param("id", id)
            .query(UUID.class)
            .single();
    assertThat(stored).isEqualTo(pasta);
  }

  @Test
  void reads_seeOnlyTheBoundTenantsRows() {
    UUID carbonara = saveAs(pasta, "carbonara");
    saveAs(tacos, "al pastor");

    try (TenantContext.Scope scope = TenantContext.open(tacos)) {
      Long count = transaction.execute(s -> probes.count());
      Optional<TenancyProbe> other = transaction.execute(s -> probes.findById(carbonara));
      assertThat(count).isEqualTo(1);
      assertThat(other).isEmpty();
    }
    try (TenantContext.Scope scope = TenantContext.open(pasta)) {
      Optional<TenancyProbe> own = transaction.execute(s -> probes.findById(carbonara));
      assertThat(own).get().extracting(TenancyProbe::getName).isEqualTo("carbonara");
    }
  }

  @Test
  void repository_withNoTenantBound_throws() {
    saveAs(pasta, "carbonara");

    assertThatThrownBy(() -> transaction.execute(s -> probes.count()))
        .isInstanceOf(InvalidDataAccessApiUsageException.class)
        .hasMessageContaining("No tenant is bound");
  }

  @Test
  void repository_inTransactionStartedForAnotherTenant_throws() {
    assertThatThrownBy(() ->
            transaction.executeWithoutResult(s -> {
              entityManager.createQuery("select count(t) from Tenant t").getSingleResult();
              try (TenantContext.Scope scope = TenantContext.open(pasta)) {
                probes.count();
              }
            }))
        .isInstanceOf(InvalidDataAccessApiUsageException.class)
        .hasMessageContaining("another tenant");
  }

  @Test
  void queryOutsideRepositories_withNoTenantBound_seesNoTenantsRows() {
    saveAs(pasta, "carbonara");

    Long visible =
        transaction.execute(s ->
            entityManager
                .createQuery("select count(p) from TenancyProbe p", Long.class)
                .getSingleResult());
    assertThat(visible).isZero();
  }

  @Test
  void save_ofOneTenantsRowUnderAnother_isRefused() {
    UUID id = saveAs(pasta, "carbonara");
    TenancyProbe loaded;
    try (TenantContext.Scope scope = TenantContext.open(pasta)) {
      loaded = transaction.execute(s -> probes.findById(id).orElseThrow());
    }

    try (TenantContext.Scope scope = TenantContext.open(tacos)) {
      // Under the other tenant Hibernate cannot see the row, so it reports it as gone.
      assertThatThrownBy(() -> transaction.execute(s -> probes.save(loaded)))
          .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }
    UUID stored =
        jdbc.sql("select tenant_id from tenancy_probes where id = :id")
            .param("id", id)
            .query(UUID.class)
            .single();
    assertThat(stored).isEqualTo(pasta);
  }
}
