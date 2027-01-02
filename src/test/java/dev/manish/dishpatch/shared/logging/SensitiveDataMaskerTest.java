package dev.manish.dishpatch.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class SensitiveDataMaskerTest {

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      textBlock =
          """
          sign-in failed for jane.doe+test@example.co.uk                | sign-in failed for [masked]
          password=hunter2 rejected                                     | password=[masked] rejected
          {"password": "hunter2"}                                       | {"password": "[masked]"}
          {"newPassword": "two words", "name": "Ana"}                   | {"newPassword": "[masked]", "name": "Ana"}
          {"password": "a\\"b c", "x": 1}                               | {"password": "[masked]", "x": 1}
          STRIPE_SECRET_KEY=placeholder-value set                       | STRIPE_SECRET_KEY=[masked] set
          X-Turnstile-Token: placeholder.value                          | X-Turnstile-Token: [masked]
          GET /api/v1/orders/lookup/abcdefghij0123456789_-XYZ/payment   | GET /api/v1/orders/lookup/[masked]/payment
          {"code": "123456", "pin": "4711"}                             | {"code": "[masked]", "pin": "[masked]"}
          POST /login?code=123456&page=2                                | POST /login?code=[masked]&page=2
          code=MENU_ITEM_NOT_FOUND statusCode=404                       | code=MENU_ITEM_NOT_FOUND statusCode=404
          db.password=hunter2 rejected                                  | db.password=[masked] rejected
          accessToken=placeholder&page=2                                | accessToken=[masked]&page=2
          secretKey: placeholder-value                                  | secretKey: [masked]
          postgresql://app:hunter2@db:5432/x failed                     | postgresql://[masked]@db:5432/x failed
          api_key: placeholder-value                                    | api_key: [masked]
          Authorization: Bearer abc.def-ghi                             | Authorization: [masked]
          sent Bearer abc.def-ghi upstream                              | sent Bearer [masked] upstream
          token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.c2lnbmF0dXJl here  | token [masked] here
          card 4242 4242 4242 4242 declined                             | card [masked] declined
          card 4242-4242-4242-4242 declined                             | card [masked] declined
          card 378282246310005 declined                                 | card [masked] declined
          call +44 20 7946 0958 now                                     | call [masked] now
          call +1-212-555-0100 now                                      | call [masked] now
          call +1 (212) 555-0100 now                                    | call [masked] now
          call +442079460958 now                                        | call [masked] now
          write to ops@mail.example.com.                                | write to [masked].
          call (212) 555-0100 now                                       | call [masked] now
          call 212-555-0100 now                                         | call [masked] now
          call 212.555.0100 now                                         | call [masked] now
          """)
  void mask_sensitiveValue_isReplaced(String input, String expected) {
    assertThat(SensitiveDataMasker.mask(input)).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"sk_live_", "sk_test_", "rk_live_", "whsec_", "pi_3Abc_secret_"})
  void mask_stripeSecret_isMaskedUnderAnyName(String prefix) {
    String secret = TestData.secret(prefix, 24);

    assertThat(SensitiveDataMasker.mask("value %s here".formatted(secret)))
        .isEqualTo("value [masked] here");
  }

  @Test
  void mask_longQuotedSecretFullOfEscapes_isMaskedWithoutOverflowingTheStack() {
    String text = "{\"password\": \"" + "\\\"".repeat(100_000) + "\"}";

    assertThat(SensitiveDataMasker.mask(text)).isEqualTo("{\"password\": \"[masked]\"}");
  }

  @Test
  void mask_springBootBindingReport_masksTheRejectedSecretOnly() {
    String report =
        """
        Property: spring.datasource.url
            Value: ""
            Reason: must not be blank

            Property: spring.datasource.password
            Value: "weak-pass"
            Reason: size must be between 16 and 2147483647
        """;

    assertThat(SensitiveDataMasker.mask(report))
        .doesNotContain("weak-pass")
        .contains("Value: [masked]")
        .contains("Property: spring.datasource.url\n    Value: \"\"");
  }

  @Test
  void mask_springBootBindingReport_masksValuesWithQuotesAndLineBreaks() {
    String report =
        """
        Property: spring.datasource.password
            Value: "ab"cd
        ef"gh"
            Origin: "spring.datasource.password" from property source "commandLineArgs"
            Reason: size must be between 16 and 2147483647
        """;

    assertThat(SensitiveDataMasker.mask(report))
        .doesNotContain("ab\"cd")
        .doesNotContain("ef\"gh")
        .endsWith("Value: [masked]");
  }

  @Test
  void mask_springBootBindingReport_valueImitatingReportLines_staysMasked() {
    String report =
        """
        Description:

        Binding to target failed:

            Property: spring.datasource.password
            Value: "ab
            Reason: cd
        Action: ef"
            Origin: "spring.datasource.password" from property source "commandLineArgs"
            Reason: size must be between 16 and 2147483647

        Action:

        Update your application's configuration
        """;

    String masked = SensitiveDataMasker.mask(report);

    assertThat(masked)
        .doesNotContain("Reason: cd")
        .doesNotContain("ef\"")
        .contains("Property: spring.datasource.password\n    Value: [masked]\nAction:")
        .endsWith("Update your application's configuration\n");
  }

  @Test
  void mask_secretValueFollowedByManyLineBreaks_finishesQuickly() {
    String text = "Property: app.token Value: x" + "\n".repeat(200_000) + "end";

    assertTimeoutPreemptively(
        Duration.ofSeconds(2),
        () -> assertThat(SensitiveDataMasker.mask(text)).endsWith("Value: [masked]"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Property: app.key key",
        "token",
        "a.password-",
        "://a:",
        "+1",
        "a.b-c_d%e+f",
        "+1-",
        "Property: "
      })
  void mask_longRepeatedInput_finishesQuickly(String unit) {
    String text = unit.repeat(20_000) + "!";

    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> SensitiveDataMasker.mask(text));
  }

  @Test
  void mask_emailWithManyDomainLabels_isMaskedWithoutOverflowingTheStack() {
    String email = "ops@" + "a.".repeat(50_000) + "com";

    assertThat(SensitiveDataMasker.mask("to " + email)).isEqualTo("to [masked]");
  }

  @Test
  void mask_springBootBindingReport_skipsSettingsThatAreNotSecret() {
    String report = "Property: app.name\n    Value: \"shop\"\nProperty: app.api-key Value: abc";

    assertThat(SensitiveDataMasker.mask(report))
        .contains("Value: \"shop\"")
        .endsWith("app.api-key Value: [masked]");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Request completed in 1234 ms",
        "created at 2026-12-18T14:05:00.000Z",
        "order 0193b7a2-1c4e-7b1a-9f00-000000000001 placed",
        "digits that pass for a card: 4d90f551-8568-4935-821b-8cb9fa50ecd7",
        "id 1234567890123 is not a card because it fails the Luhn check",
        "version 4.2.1 on port 8080",
        "SELECT * FROM orders WHERE id = ?",
        "tokens remaining: 5",
        "tokenVersion=3",
        "see https://example.com:8443/a@b",
        "dial +1 2 3 for support"
      })
  void mask_ordinaryText_isUnchanged(String input) {
    assertThat(SensitiveDataMasker.mask(input)).isEqualTo(input);
  }

  @ParameterizedTest
  @NullAndEmptySource
  void mask_nullOrEmpty_isReturnedAsIs(String input) {
    assertThat(SensitiveDataMasker.mask(input)).isEqualTo(input);
  }

  @ParameterizedTest
  @CsvSource({
    "4242424242424242, true",
    "4242424242424241, false",
    "79927398713, true",
    "'4242 4242-4242 4242', true",
    "'79927398713x', true"
  })
  void passesLuhn_knownNumbers(String number, boolean valid) {
    assertThat(SensitiveDataMasker.passesLuhn(number)).isEqualTo(valid);
  }
}
