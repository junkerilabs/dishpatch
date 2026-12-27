package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * The browser's CSRF flow for sign-in and refresh, with the real cookie store: fetch the
 * __Host-XSRF-TOKEN cookie, then send it back in the X-XSRF-TOKEN header.
 *
 * <p>A fresh context, because spring-security-test's {@code csrf()} helper, used by other tests,
 * swaps the CSRF token store of the shared filter for one that writes no cookie.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
class CsrfCookieIT {

  @Autowired private MockMvc mvc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  /** Both names work until every web app reads the new one (KAN-327). */
  @ParameterizedTest
  @ValueSource(strings = {"__Host-XSRF-TOKEN", "XSRF-TOKEN"})
  @SuppressWarnings("try")
  void csrfCookieInHeader_letsTheBrowserSignInAndRefresh(String cookieName) throws Exception {
    String slug = "t-" + UUID.randomUUID();
    UUID tenantId = UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(tenantId, slug, slug)
        .update();
    String email = TestData.email();
    String password = TestData.password();
    try (TenantContext.Scope scope = TenantContext.open(tenantId)) {
      users.save(new User(email, passwordEncoder.encode(password), "Ana", Role.CUSTOMER));
    }
    String credentials = json.writeValueAsString(Map.of("email", email, "password", password));

    MvcResult csrf =
        mvc.perform(get("/api/v1/auth/csrf").header("X-Tenant", slug))
            .andExpect(status().isNoContent())
            .andReturn();
    // MockMvc's getCookie can miss a cookie written by the filter chain, so read the header.
    String setCookie =
        csrf.getResponse().getHeaders("Set-Cookie").stream()
            .filter(cookie -> cookie.startsWith("%s=".formatted(cookieName)))
            .findFirst()
            .orElseThrow();
    assertThat(setCookie).doesNotContain("HttpOnly");
    String token = setCookie.substring(cookieName.length() + 1, setCookie.indexOf(';'));

    Cookie xsrf = new Cookie(cookieName, token);
    Cookie refresh =
        mvc.perform(
                post("/api/v1/auth/login")
                    .header("X-Tenant", slug)
                    .header("X-XSRF-TOKEN", token)
                    .cookie(xsrf)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(credentials))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getCookie(SignInController.REFRESH_COOKIE);

    mvc.perform(
            post("/api/v1/auth/refresh")
                .header("X-Tenant", slug)
                .header("X-XSRF-TOKEN", token)
                .cookie(refresh, xsrf))
        .andExpect(status().isOk());
    mvc.perform(
            post("/api/v1/auth/login")
                .header("X-Tenant", slug)
                .header("X-XSRF-TOKEN", TestData.secret("", 36))
                .cookie(xsrf)
                .contentType(MediaType.APPLICATION_JSON)
                .content(credentials))
        .andExpect(status().isForbidden());
  }
}
