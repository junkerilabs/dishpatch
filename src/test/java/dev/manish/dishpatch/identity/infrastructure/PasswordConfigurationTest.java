package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder.BCryptVersion;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PasswordConfigurationTest {

  private static final String PASSWORD = TestData.password();

  private final PasswordEncoder encoder = new PasswordConfiguration().passwordEncoder();

  @Test
  void encode_newPassword_isPrefixedBcryptAtCost12() {
    String hash = encoder.encode(PASSWORD);

    assertThat(hash).startsWith("{bcrypt}$2a$12$");
    assertThat(encoder.matches(PASSWORD, hash)).isTrue();
    assertThat(encoder.matches(TestData.password(), hash)).isFalse();
    assertThat(encoder.upgradeEncoding(hash)).isFalse();
  }

  @Test
  void matches_prefixedLegacyBcryptHash_verifiesAndAsksForUpgrade() {
    String legacy = "{bcrypt}" + new BCryptPasswordEncoder(BCryptVersion.$2A, 10).encode(PASSWORD);

    assertThat(encoder.matches(PASSWORD, legacy)).isTrue();
    assertThat(encoder.upgradeEncoding(legacy)).isTrue();
  }

  @Test
  void matches_unprefixedLegacy2bHash_verifiesAndAsksForUpgrade() {
    String legacy = new BCryptPasswordEncoder(BCryptVersion.$2B, 10).encode(PASSWORD);

    assertThat(encoder.matches(PASSWORD, legacy)).isTrue();
    assertThat(encoder.upgradeEncoding(legacy)).isTrue();
  }

  @Test
  void matches_plainTextStoredAsNoop_isRejected() {
    assertThat(encoder.matches(PASSWORD, "{noop}" + PASSWORD)).isFalse();
  }

  @Test
  void pwnedPasswords_leakedPassword_isCompromisedAndSendsOnlyThePrefixWithPadding() {
    RestClient.Builder client = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    // SHA-1 of "password1" is E38AD214943DAAD1D64C102FAEC29DE4AFE9DA3D.
    server
        .expect(requestTo(PasswordConfiguration.HIBP_RANGE_API + "E38AD"))
        .andExpect(header("Add-Padding", "true"))
        .andRespond(
            withSuccess(
                "0018A45C4D1DEF81644B54AB7F969B88D65:0\r\n"
                    + "214943DAAD1D64C102FAEC29DE4AFE9DA3D:2413945\r\n",
                MediaType.TEXT_PLAIN));

    CompromisedPasswordChecker checker = PasswordConfiguration.pwnedPasswords(client);

    assertThat(checker.check("password1").isCompromised()).isTrue();
    assertThatNoException().isThrownBy(server::verify);
  }

  @Test
  void pwnedPasswords_unknownPassword_isNotCompromised() {
    RestClient.Builder client = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    server
        .expect(requestTo(PasswordConfiguration.HIBP_RANGE_API + "E38AD"))
        .andRespond(withSuccess("0018A45C4D1DEF81644B54AB7F969B88D65:0\r\n", MediaType.TEXT_PLAIN));

    CompromisedPasswordChecker checker = PasswordConfiguration.pwnedPasswords(client);

    assertThat(checker.check("password1").isCompromised()).isFalse();
  }

  @Test
  void combined_apiDown_allowsUnlistedPasswordAfterAskingTheApi() throws NoSuchAlgorithmException {
    RestClient.Builder client = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    // PASSWORD is random, so it is not on the bundled list; the API is asked for its prefix.
    String prefix =
        HexFormat.of()
            .withUpperCase()
            .formatHex(
                MessageDigest.getInstance("SHA-1")
                    .digest(PASSWORD.getBytes(StandardCharsets.UTF_8)))
            .substring(0, 5);
    server
        .expect(requestTo(PasswordConfiguration.HIBP_RANGE_API + prefix))
        .andRespond(withServerError());
    CompromisedPasswordChecker checker =
        PasswordConfiguration.combined(
            new CommonPasswords(CommonPasswords.LIST),
            PasswordConfiguration.pwnedPasswords(client));

    assertThat(checker.check(PASSWORD).isCompromised()).isFalse();
    assertThatNoException().isThrownBy(server::verify);
  }

  @Test
  void combined_commonPassword_neverAsksTheApi() {
    AtomicBoolean asked = new AtomicBoolean();
    CompromisedPasswordChecker checker =
        PasswordConfiguration.combined(
            new CommonPasswords(CommonPasswords.LIST),
            password -> {
              asked.set(true);
              return new CompromisedPasswordDecision(false);
            });

    assertThat(checker.check("Password1").isCompromised()).isTrue();
    assertThat(asked).isFalse();
  }

  @Test
  void combined_uncommonPassword_usesTheApiAnswer() {
    CompromisedPasswordChecker checker =
        PasswordConfiguration.combined(
            new CommonPasswords(CommonPasswords.LIST),
            password -> new CompromisedPasswordDecision(true));

    assertThat(checker.check(PASSWORD).isCompromised()).isTrue();
  }
}
