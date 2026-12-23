package dev.manish.dishpatch.platform.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Deleting a tenant removes its domains. The runtime login may not delete tenants (KAN-288), so
 * this runs as the schema owner throughout, outside any test transaction: the owner's own
 * connection could not see rows an uncommitted test transaction wrote.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class TenantDomainCascadeIT {

  @Autowired private SchemaOwner schemaOwner;

  @Test
  void deleteTenant_withDomains_removesTheDomains() {
    JdbcClient owner = schemaOwner.jdbc();
    UUID tenantId = UUID.randomUUID();
    owner
        .sql("insert into tenants (id, slug, name) values (:id, :slug, 'Domain Owner')")
        .param("id", tenantId)
        .param("slug", "domain-owner-" + TestData.hex(6))
        .update();
    owner
        .sql(
            """
            insert into tenant_domains (id, tenant_id, domain, verification_token, verified_at)
            values (:id, :tenantId, :domain, :token, CURRENT_TIMESTAMP)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenantId)
        .param("domain", "order-%s.example.com".formatted(TestData.hex(6)))
        .param("token", TestData.hex(32))
        .update();

    owner.sql("delete from tenants where id = :id").param("id", tenantId).update();

    assertThat(
            owner
                .sql("select count(*) from tenant_domains where tenant_id = :id")
                .param("id", tenantId)
                .query(Long.class)
                .single()
                .longValue())
        .isZero();
  }
}
