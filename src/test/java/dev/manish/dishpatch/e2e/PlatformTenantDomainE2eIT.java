package dev.manish.dishpatch.e2e;

import static org.mockito.BDDMockito.given;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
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
    String email = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(email, passwordEncoder.encode(PASSWORD), "Olga"));
    Tenant restaurant = newTenant();
    ApiSession operator = browser(restaurant);
    operator.signInAsOperator(email, PASSWORD);
    String domains = "/api/v1/platform/tenants/" + restaurant.getId() + "/domains";
    String host = "order-" + UUID.randomUUID().toString().substring(0, 8) + ".example.com";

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
        .post(domains + "/" + added.get("id") + "/verification", null)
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
        .send(HttpMethod.DELETE, domains + "/" + added.get("id"), null, headers -> {})
        .expectStatus()
        .isNoContent();
    operator.get(domains).expectStatus().isOk().expectBody().jsonPath("$.length()").isEqualTo(0);
  }
}
