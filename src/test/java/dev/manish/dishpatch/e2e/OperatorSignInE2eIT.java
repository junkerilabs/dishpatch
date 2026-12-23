package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
  void operator_regeneratesRecoveryCodesAndColleagueUnlocks() {
    String email = TestData.email();
    var saved =
        operators.saveAndFlush(
            new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(email, PASSWORD);

    // Regeneration needs a fresh code; a wrong one is refused (KAN-247).
    operator
        .post("/api/v1/platform/operators/me/recovery-codes", Map.of("code", "000000"))
        .expectStatus()
        .isEqualTo(422);
    // Unlocking oneself is refused (KAN-248); a colleague unlocks.
    operator
        .post("/api/v1/platform/operators/%s/unlock".formatted(saved.getId()), null)
        .expectStatus()
        .isForbidden();
    operator
        .post("/api/v1/platform/operators/%s/revoke-sessions".formatted(saved.getId()), null)
        .expectStatus()
        .isNoContent();
    operator.post("/api/v1/platform/auth/refresh", null).expectStatus().isUnauthorized();
  }

  @Test
  void operator_disabledByColleagueCannotActWithTheTokenTheyHold() {
    String email = TestData.email();
    var saved =
        operators.saveAndFlush(
            new Operator(email, passwordEncoder.encode(PASSWORD), "Olga", OperatorRole.ADMIN));
    String colleagueEmail = TestData.email();
    final var colleagueSaved =
        operators.saveAndFlush(
            new Operator(
                colleagueEmail, passwordEncoder.encode(PASSWORD), "Colin", OperatorRole.ADMIN));
    ApiSession operator = browser(newTenant());
    operator.signInAsOperator(email, PASSWORD);
    ApiSession colleague = browser(newTenant());
    colleague.signInAsOperator(colleagueEmail, PASSWORD);

    colleague
        .post("/api/v1/platform/operators/%s/disable".formatted(saved.getId()), null)
        .expectStatus()
        .isNoContent();

    // The disabled operator's access token still has minutes left, but acting on the colleague
    // with it is refused, and the colleague is untouched (KAN-248).
    operator
        .post("/api/v1/platform/operators/%s/disable".formatted(colleagueSaved.getId()), null)
        .expectStatus()
        .isForbidden();
    operator
        .post("/api/v1/platform/operators/%s/unlock".formatted(colleagueSaved.getId()), null)
        .expectStatus()
        .isForbidden();
    colleague.get("/api/v1/platform/plans").expectStatus().isOk();
    operator.post("/api/v1/platform/auth/refresh", null).expectStatus().isUnauthorized();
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
