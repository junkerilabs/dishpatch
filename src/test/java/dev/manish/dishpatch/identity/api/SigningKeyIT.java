package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jwt.SignedJWT;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.AccessTokenProperties;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestKeys;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * The application after its customer audience moved to a private key while staff kept their secret
 * (KAN-183): what it signs, what it publishes and what it still accepts.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class SigningKeyIT {

  private static final String PASSWORD = TestData.password();

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private AccessTokenProperties settings;
  @Autowired private JsonMapper json;

  private Tenant tenant;
  private User customer;

  @DynamicPropertySource
  static void customerPrivateKey(DynamicPropertyRegistry registry) {
    String key = TestKeys.rsa(2048);
    registry.add("dishpatch.security.access-tokens.private-keys.customer", () -> key);
  }

  @BeforeEach
  void saveCustomer() {
    String slug = "t-" + UUID.randomUUID();
    tenant = tenants.save(new Tenant(slug, slug));
    customer =
        TwoTenants.as(
            tenant,
            () ->
                users.save(
                    new User(
                        TestData.email(),
                        passwordEncoder.encode(PASSWORD),
                        TestData.fullName(),
                        Role.CUSTOMER)));
  }

  @Test
  void login_customer_getsTokenThePublishedKeyVerifies() throws Exception {
    SignedJWT token = SignedJWT.parse(signIn());

    JWKSet published = JWKSet.parse(keys("customer"));

    var key = published.getKeyByKeyId(token.getHeader().getKeyID());
    assertThat(key.isPrivate()).isFalse();
    assertThat(token.verify(new RSASSAVerifier(key.toRSAKey()))).isTrue();
    readProfile(token.serialize());
  }

  @Test
  void profile_tokenSignedWithTheSecretBeforeTheSwitch_isStillAccepted() throws Exception {
    AccessTokenProperties before =
        new AccessTokenProperties(
            settings.issuer(),
            settings.timeToLive(),
            settings.customerKeys(),
            settings.staffKeys(),
            settings.operatorKeys(),
            settings.operatorTimeToLive(),
            settings.operatorPasswordStepTimeToLive(),
            AccessTokenProperties.PrivateKeys.NONE);
    String token =
        new AccessTokenIssuer(before, Clock.systemUTC())
            .issueForTenant(
                TokenAudience.CUSTOMER,
                customer.getId(),
                tenant.getId(),
                List.of("CUSTOMER"),
                true,
                customer.getTokenVersion())
            .value();

    readProfile(token);
  }

  @Test
  void getSigningKeys_audienceThatSignsWithSecret_publishesNothing() throws Exception {
    mvc.perform(get("/.well-known/jwks/staff"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.keys").isEmpty())
        .andExpect(matchesContract());
  }

  @Test
  void getSigningKeys_unknownAudience_isNotFound() throws Exception {
    mvc.perform(get("/.well-known/jwks/kitchen"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());
  }

  private String keys(String audience) throws Exception {
    return mvc.perform(get("/.well-known/jwks/{audience}", audience))
        .andExpect(status().isOk())
        .andExpect(header().string("Cache-Control", "max-age=300, public"))
        .andExpect(matchesContract())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private void readProfile(String token) throws Exception {
    mvc.perform(
            get("/api/v1/me")
                .header("X-Tenant", tenant.getSlug())
                .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value(customer.getEmail()));
  }

  private String signIn() throws Exception {
    String body =
        mvc.perform(
                post(SignInController.AUTH_PATH + "/login")
                    .with(csrf())
                    .header("X-Tenant", tenant.getSlug())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        json.writeValueAsString(
                            Map.of("email", customer.getEmail(), "password", PASSWORD))))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).path("accessToken").asString();
  }
}
