package dev.manish.dishpatch.e2e;

import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** An operator adds a storefront domain, verifies it by DNS and removes it (KAN-158). */
class PlatformTenantDomainE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @MockitoBean private DnsTxtRecords dns;

  @Test
  void operator_addsVerifiesAndRemovesDomain() {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.ADMIN));
    Tenant restaurant = newTenant();
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(email, PASSWORD);
    String domains = "/api/v1/platform/tenants/%s/domains".formatted(restaurant.getId());
    String host = "order-%s.example.com".formatted(UUID.randomUUID().toString().substring(0, 8));

    Map<?, ?> added =
        operator
            .post(domains, Map.of("domain", host))
            .expectStatus()
            .isCreated()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody();
    Map<?, ?> record = (Map<?, ?>) added.get("verificationRecord");
    given(dns.lookUp(record.get("name").toString()))
        .willReturn(List.of(record.get("value").toString()));

    operator
        .post("%s/%s/verification".formatted(domains, added.get("id")), null)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.verified")
        .isEqualTo(true);
    operator
        .get(domains)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$[0].domain")
        .isEqualTo(host);
    operator
        .send(HttpMethod.DELETE, "%s/%s".formatted(domains, added.get("id")), null, headers -> {})
        .expectStatus()
        .isNoContent();
    operator.get(domains).expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
  }
}
