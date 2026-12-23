package dev.manish.dishpatch.platform.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.hibernate.Hibernate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

/**
 * Maps {@link TenantDomain} and proves the constraints of {@code tenant_domains}. Each test runs in
 * a transaction that is rolled back.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
@Transactional
class TenantDomainRepositoryIT {

  @Autowired private TenantRepository tenants;
  @Autowired private TenantDomainRepository domains;
  @Autowired private EntityManager entityManager;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private JdbcClient jdbc;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("pasta-place", "Pasta Place"));
    entityManager.flush();
    jdbc = JdbcClient.create(dataSource);
  }

  private void insertDomain(String domain) {
    jdbc.sql(
            """
            insert into tenant_domains (id, tenant_id, domain, verification_token, verified_at) \
            values (:id, :tenantId, :domain, :token, CURRENT_TIMESTAMP)\
            """)
        .param("id", UUID.randomUUID())
        .param("token", TestData.hex(32))
        .param("tenantId", tenant.getId())
        .param("domain", domain)
        .update();
  }

  @Test
  void findByDomain_savedInMixedCase_returnsDomainWithItsTenant() {
    TenantDomain domain = new TenantDomain(tenant, "  Order.PastaPlace.com ");
    domain.markVerified(Instant.now());
    domains.save(domain);
    entityManager.flush();
    entityManager.clear();

    TenantDomain found =
        domains
            .findByDomainAndVerifiedAtIsNotNull(TenantDomain.normalize("ORDER.pastaplace.COM"))
            .orElseThrow();

    assertThat(found.getDomain()).isEqualTo("order.pastaplace.com");
    assertThat(found.getId().version()).isEqualTo(7);
    assertThat(found.getCreatedAt()).isNotNull();
    assertThat(Hibernate.isInitialized(found.getTenant())).isTrue();
    assertThat(found.getTenant().getSlug()).isEqualTo("pasta-place");
  }

  @Test
  void findByDomain_unknownHost_isEmpty() {
    assertThat(domains.findByDomainAndVerifiedAtIsNotNull("unknown.example.com")).isEmpty();
  }

  @Test
  void findByDomain_unverified_isEmpty() {
    domains.save(new TenantDomain(tenant, "order.pastaplace.com"));
    entityManager.flush();

    assertThat(domains.findByDomainAndVerifiedAtIsNotNull("order.pastaplace.com")).isEmpty();
  }

  @Test
  void findFirstVerified_returnsTheHostVerifiedFirstAndSkipsUnverifiedOnes() {
    Instant now = Instant.now();
    domains.save(new TenantDomain(tenant, "aaa.pastaplace.com"));
    TenantDomain later = new TenantDomain(tenant, "bbb.pastaplace.com");
    later.markVerified(now);
    domains.save(later);
    TenantDomain first = new TenantDomain(tenant, "order.pastaplace.com");
    first.markVerified(now.minusSeconds(3600));
    domains.save(first);
    entityManager.flush();

    assertThat(
            domains.findFirstByTenantIdAndVerifiedAtIsNotNullOrderByVerifiedAtAscDomainAsc(
                tenant.getId()))
        .map(TenantDomain::getDomain)
        .contains("order.pastaplace.com");
  }

  @Test
  void findFirstVerified_noVerifiedHost_isEmpty() {
    domains.save(new TenantDomain(tenant, "order.pastaplace.com"));
    entityManager.flush();

    assertThat(
            domains.findFirstByTenantIdAndVerifiedAtIsNotNullOrderByVerifiedAtAscDomainAsc(
                tenant.getId()))
        .isEmpty();
  }

  @Test
  void save_domainOfAnotherTenant_isRejected() {
    domains.save(new TenantDomain(tenant, "order.pastaplace.com"));
    entityManager.flush();
    Tenant other = tenants.save(new Tenant("taco-stand", "Taco Stand"));
    domains.save(new TenantDomain(other, "ORDER.pastaplace.com"));

    assertThatThrownBy(entityManager::flush)
        .isInstanceOf(org.hibernate.exception.ConstraintViolationException.class)
        .hasMessageContaining("uq_tenant_domains_domain");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Order.PastaPlace.com",
        "localhost",
        "pasta place.com",
        "-pasta.com",
        "pasta.com."
      })
  void insert_invalidOrUppercaseDomain_isRejected(String domain) {
    assertThatThrownBy(() -> insertDomain(domain))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("ck_tenant_domains_domain");
  }

  @ParameterizedTest
  @ValueSource(strings = {"pastaplace.com", "order.pasta-place.co.uk", "xn--pizza-9ra.example"})
  void insert_validDomain_isAccepted(String domain) {
    insertDomain(domain);

    assertThat(domains.findByDomainAndVerifiedAtIsNotNull(domain)).isPresent();
  }
}
