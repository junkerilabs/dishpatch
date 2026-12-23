package dev.manish.dishpatch.shared.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sends cross-tenant requests through the application's real filter chain, so the tenant check
 * fails the build if the filter order ever changes and it runs before the tenant is bound.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({PostgresContainerConfiguration.class, TenantMatchIT.EchoController.class})
class TenantMatchIT {

  private static final String PATH = "/api/v1/tenant-match-it";

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer accessTokens;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;

  private JdbcClient jdbc;
  private UUID tenantId;
  private String slug;
  private String otherSlug;

  /** An open handler, so only the tenant check can refuse the request. */
  @RestController
  static class EchoController {

    @PermitAll
    @GetMapping(PATH)
    String echo() {
      return "ok";
    }
  }

  @BeforeEach
  void createTenants() {
    jdbc = JdbcClient.create(dataSource);
    tenantId = UUID.randomUUID();
    slug = tenant(tenantId);
    otherSlug = tenant(UUID.randomUUID());
  }

  @AfterEach
  void removeTenants() {
    schemaOwner
        .jdbc()
        .sql("delete from tenants where slug in (:slugs)")
        .param("slugs", List.of(slug, otherSlug))
        .update();
  }

  @Test
  void request_withTokenForTheNamedTenant_isAllowed() throws Exception {
    mvc.perform(get(PATH).header("X-Tenant", slug).header("Authorization", bearer()))
        .andExpect(status().isOk())
        .andExpect(content().string("ok"));
  }

  @Test
  void request_withTokenForAnotherTenant_isRefused() throws Exception {
    mvc.perform(get(PATH).header("X-Tenant", otherSlug).header("Authorization", bearer()))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_MISMATCH"));
  }

  private String bearer() {
    return "Bearer "
        + accessTokens
            .issueForTenant(
                TokenAudience.CUSTOMER, UUID.randomUUID(), tenantId, List.of("CUSTOMER"), true)
            .value();
  }

  private String tenant(UUID id) {
    String tenantSlug = "tm-" + id.toString().substring(0, 8);
    jdbc.sql("insert into tenants (id, slug, name) values (:id, :slug, :slug)")
        .param("id", id)
        .param("slug", tenantSlug)
        .update();
    return tenantSlug;
  }
}
