package dev.manish.dishpatch.shared.security;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** Platform routes answer only from the configured networks (KAN-155). */
@SpringBootTest(
    properties = "dishpatch.security.platform-access.allowed-networks=10.9.9.0/24, 192.0.2.7")
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformNetworkIT {

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  @Test
  void platformRoutes_fromOutsideTheNetworks_areRefusedEvenWithAnOperatorToken() throws Exception {
    String operator =
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();

    mvc.perform(
            get("/api/v1/platform/plans").header("Authorization", "Bearer %s".formatted(operator)))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/v1/platform/auth/logout").with(csrf()))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void platformRoutes_fromAnAllowedNetwork_answer() throws Exception {
    String operator =
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();

    mvc.perform(
            get("/api/v1/platform/plans")
                .header("Authorization", "Bearer %s".formatted(operator))
                .with(request -> {
                  request.setRemoteAddr("10.9.9.42");
                  return request;
                }))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/v1/platform/auth/logout")
                .with(csrf())
                .with(request -> {
                  request.setRemoteAddr("192.0.2.7");
                  return request;
                }))
        .andExpect(status().isNoContent());
  }

  @Test
  void tenantRoutes_areNotLimitedByTheNetworks() throws Exception {
    String slug = "t-%s".formatted(UUID.randomUUID());
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();

    mvc.perform(get("/api/v1/auth/csrf").header("X-Tenant", slug))
        .andExpect(status().isNoContent());
  }
}
