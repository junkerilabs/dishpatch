package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * A platform operator signs in over HTTP, manages plans, refreshes the session and signs out
 * (KAN-155). The operator's token is refused on the restaurant's admin routes.
 */
class OperatorSignInE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_signsInManagesPlansRefreshesAndSignsOut() {
    String email = "ops-" + UUID.randomUUID() + "@example.com";
    operators.saveAndFlush(new Operator(email, passwordEncoder.encode(PASSWORD), "Olga"));
    ApiSession operator = browser(newTenant());

    operator.signInAsOperator(email, PASSWORD);
    operator
        .post(
            "/api/v1/platform/plans",
            Map.of(
                "code",
                "e2e-" + UUID.randomUUID().toString().substring(0, 6),
                "terms",
                Map.of("name", "E2E", "price", "19.00", "currency", "USD", "trialDays", 0)))
        .expectStatus()
        .isCreated();
    operator.get("/api/v1/admin/locations").expectStatus().isUnauthorized();

    String firstRefresh = operator.operatorRefreshToken();
    operator.post("/api/v1/platform/auth/refresh", null).expectStatus().isOk();
    assertThat(operator.operatorRefreshToken()).isNotNull().isNotEqualTo(firstRefresh);
    operator.get("/api/v1/platform/plans").expectStatus().isOk();

    operator.post("/api/v1/platform/auth/logout", null).expectStatus().isNoContent();
    assertThat(operator.operatorRefreshToken()).isNull();
  }
}
