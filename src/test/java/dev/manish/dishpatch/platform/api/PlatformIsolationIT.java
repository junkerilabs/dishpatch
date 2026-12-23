package dev.manish.dishpatch.platform.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.domain.TenantDomain;
import dev.manish.dishpatch.platform.infrastructure.TenantDomainRepository;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Platform and tenant routes stay apart, and a tenant's status takes effect on every instance at
 * once (KAN-165). A status written straight to the database stands for a change made through
 * another instance, which this instance's memory never saw.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformIsolationIT {

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private TenantDomainRepository domains;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private String host;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("iso-%s".formatted(UUID.randomUUID()), "Isolation"));
    host = "order.%s.example.com".formatted(tenant.getSlug());
    TenantDomain domain = new TenantDomain(tenant, host);
    domain.markVerified(Instant.now());
    domains.save(domain);
  }

  @Test
  void statusChangedElsewhere_takesEffectOnTheNextRequest() throws Exception {
    byHeader().andExpect(status().isOk());
    byHost().andExpect(status().isOk());

    setStatus("SUSPENDED");
    byHeader()
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
    byHost().andExpect(status().isForbidden());

    setStatus("ARCHIVED");
    byHeader()
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TENANT_NOT_FOUND"));
    byHost().andExpect(status().isNotFound());

    setStatus("ACTIVE");
    byHeader().andExpect(status().isOk());
    byHost().andExpect(status().isOk());
  }

  @Test
  void tenantToken_isRefusedOnPlatformRoutes() throws Exception {
    String owner =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of("OWNER"), true)
            .value();

    // The same token works on its own routes, so the 401 below comes from the route boundary.
    mvc.perform(
            get("/api/v1/admin/locations")
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(owner)))
        .andExpect(status().isOk());
    mvc.perform(
            get("/api/v1/platform/tenants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(owner)))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void operatorToken_isRefusedOnTenantRoutes() throws Exception {
    String operator = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();

    mvc.perform(
            get("/api/v1/platform/tenants")
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(operator)))
        .andExpect(status().isOk());
    mvc.perform(
            get("/api/v1/admin/locations")
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(operator)))
        .andExpect(status().isUnauthorized());
  }

  private ResultActions byHeader() throws Exception {
    return mvc.perform(get("/api/v1/client-config").header("X-Tenant", tenant.getSlug()));
  }

  private ResultActions byHost() throws Exception {
    return mvc.perform(get("http://%s/api/v1/client-config".formatted(host)));
  }

  private void setStatus(String status) {
    JdbcClient.create(dataSource)
        .sql("update tenants set status = ? where id = ?")
        .params(status, tenant.getId())
        .update();
  }
}
