package dev.manish.dishpatch.identity.api;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Golden scenarios for the role field on sign-up (KAN-68, BR-005), read with the application's own
 * JSON settings. A sign-up that reads always creates a customer; {@code SignInIT} checks the
 * account's role.
 */
@JsonTest
class SignUpRoleScenariosTest {

  @Autowired private JsonMapper json;

  @ParameterizedTest(name = "{0}: {1}")
  @CsvFileSource(resources = "/scenarios/auth/sign-up-role.csv", numLinesToSkip = 1)
  void keepsTheLegacyAnswer(
      String scenario,
      String description,
      String verdict,
      String role,
      String outcome,
      String source) {
    assertThat(outcomeOf(role)).as(source).isEqualTo(outcome);
  }

  @Tag("corrected-expectation")
  @ParameterizedTest(name = "{0}: {1}")
  @CsvFileSource(resources = "/scenarios/auth/sign-up-role-corrected.csv", numLinesToSkip = 1)
  void givesTheApprovedAnswer(
      String scenario,
      String description,
      String verdict,
      String role,
      String outcome,
      String legacyValue,
      String reason,
      String decision,
      String source) {
    assertThat(outcomeOf(role))
        .as("%s (legacy %s, %s)", decision, legacyValue, reason)
        .isEqualTo(outcome);
  }

  private String outcomeOf(String role) {
    String fields =
        "\"email\":\"%s\",\"password\":\"%s\",\"name\":\"Ana\""
            .formatted(TestData.email(), TestData.password());
    String body =
        role == null ? "{%s}".formatted(fields) : "{%s,\"role\":\"%s\"}".formatted(fields, role);
    try {
      json.readValue(body, SignInController.RegisterRequest.class);
      return "ACCEPTED_AS_CUSTOMER";
    } catch (JacksonException refused) {
      return "REJECTED_UNKNOWN_FIELD";
    }
  }
}
