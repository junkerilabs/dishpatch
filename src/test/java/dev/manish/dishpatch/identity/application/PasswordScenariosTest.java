package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.error.DomainException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;

/**
 * Golden scenarios for which passwords sign-up, reset and change accept (KAN-68). The rows are in
 * {@code scenarios/auth/}; see docs/verification/golden-scenarios.md. Leaked-password checks are
 * left out: Have I Been Pwned is a new rule with no legacy value, tested in {@link
 * PasswordPolicyTest}.
 */
class PasswordScenariosTest {

  private final PasswordPolicy policy =
      new PasswordPolicy(password -> new CompromisedPasswordDecision(false));

  @ParameterizedTest(name = "{0}: {1}")
  @CsvFileSource(resources = "/scenarios/auth/passwords.csv", numLinesToSkip = 1)
  void keepsTheLegacyAnswer(
      String scenario,
      String description,
      String verdict,
      String password,
      String outcome,
      String source) {
    assertThat(outcomeOf(password)).as(source).isEqualTo(outcome);
  }

  @Tag("corrected-expectation")
  @ParameterizedTest(name = "{0}: {1}")
  @CsvFileSource(resources = "/scenarios/auth/passwords-corrected.csv", numLinesToSkip = 1)
  void givesTheApprovedAnswer(
      String scenario,
      String description,
      String verdict,
      String password,
      String outcome,
      String legacyValue,
      String reason,
      String decision,
      String source) {
    assertThat(outcomeOf(password))
        .as("%s (legacy %s, %s)", decision, legacyValue, reason)
        .isEqualTo(outcome);
  }

  private String outcomeOf(String password) {
    try {
      policy.check(password);
      return "ACCEPTED";
    } catch (DomainException refused) {
      return "REJECTED_" + refused.code().toString().substring("PASSWORD_".length());
    }
  }
}
