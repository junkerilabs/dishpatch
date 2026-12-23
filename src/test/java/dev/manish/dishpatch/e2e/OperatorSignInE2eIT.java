package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * A platform operator signs in over HTTP with a password and an authenticator app, manages plans,
 * refreshes the session and signs out (KAN-155, KAN-199). The operator's token is refused on the
 * restaurant's admin routes.
 */
class OperatorSignInE2eIT extends ApiE2eTest {

  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void operator_signsInManagesPlansRefreshesAndSignsOut() {
    String email = TestData.email();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());

    operator.signInAsOperator(email, PASSWORD);
    operator
        .post(
            "/api/v1/platform/plans",
            Map.of(
                "code",
                "e2e-%s".formatted(TestData.hex(6)),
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

    // The second sign-in asks for the code from the app set up the first time.
    operator.signInAsOperator(email, PASSWORD);
    operator.get("/api/v1/platform/plans").expectStatus().isOk();
  }

  @Test
  void passwordStepToken_worksOnceAndFullTokenCannotRestartEnrolment() {
    String email = TestData.email();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());

    operator.signInAsOperator(email, PASSWORD);
    // A full operator token is refused on the second-step endpoints (KAN-245).
    operator.post("/api/v1/platform/auth/totp/enrolment", null).expectStatus().isForbidden();
    operator
        .post("/api/v1/platform/auth/totp/verify", Map.of("code", "123456"))
        .expectStatus()
        .isForbidden();
  }

  @Test
  void passwordStepToken_newSignInSupersedesTheEarlierOne() {
    String email = TestData.email();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(email, PASSWORD);

    // Signing in again spends the earlier attempt, so its token gets no second step (KAN-245).
    String earlier =
        operator
            .post("/api/v1/platform/auth/login", Map.of("email", email, "password", PASSWORD))
            .expectStatus()
            .isOk()
            .expectBody(Map.class)
            .returnResult()
            .getResponseBody()
            .get("accessToken")
            .toString();
    operator
        .post("/api/v1/platform/auth/login", Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isOk();
    operator
        .send(
            HttpMethod.POST,
            "/api/v1/platform/auth/totp/verify",
            Map.of("code", "123456"),
            headers -> headers.setBearerAuth(earlier))
        .expectStatus()
        .isUnauthorized();

    operator.signInAsOperator(email, PASSWORD);
    operator.get("/api/v1/platform/plans").expectStatus().isOk();
  }

  @Test
  void passwordAlone_opensNoPlatformRoute() {
    String email = TestData.email();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());

    operator
        .post("/api/v1/platform/auth/login", Map.of("email", email, "password", PASSWORD))
        .expectStatus()
        .isOk();
    operator.get("/api/v1/platform/plans").expectStatus().isForbidden();
    operator
        .post("/api/v1/platform/auth/totp/verify", Map.of("code", "123456"))
        .expectStatus()
        .isEqualTo(409);
  }
}
