package dev.manish.dishpatch.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.support.TestData;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.client.support.HttpRequestWrapper;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder.BCryptVersion;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class PasswordConfigurationTest {

  private static final String PASSWORD = TestData.password();

  private final PasswordEncoder encoder = new PasswordConfiguration().passwordEncoder();

  @Test
  void encode_newPassword_isPrefixedArgon2idWithTheConfiguredCost() {
    String hash = encoder.encode(PASSWORD);

    assertThat(hash).startsWith("{argon2id}$argon2id$v=19$m=19456,t=2,p=1$");
    assertThat(encoder.matches(PASSWORD, hash)).isTrue();
    assertThat(encoder.matches(TestData.password(), hash)).isFalse();
    assertThat(encoder.upgradeEncoding(hash)).isFalse();
  }

  @ParameterizedTest
  @ValueSource(ints = {10, PasswordConfiguration.BCRYPT_STRENGTH})
  void matches_prefixedBcryptHash_verifiesAndAsksForUpgrade(int strength) {
    String older =
        "{bcrypt}" + new BCryptPasswordEncoder(BCryptVersion.$2A, strength).encode(PASSWORD);

    assertThat(encoder.matches(PASSWORD, older)).isTrue();
    assertThat(encoder.matches(TestData.password(), older)).isFalse();
    assertThat(encoder.upgradeEncoding(older)).isTrue();
  }

  @Test
  void matches_argon2idHashWithLessMemory_verifiesAndAsksForUpgrade() {
    String weaker =
        "{argon2id}"
            + new Argon2PasswordEncoder(
                    16,
                    32,
                    PasswordConfiguration.ARGON2_LANES,
                    PasswordConfiguration.ARGON2_MEMORY_KIB / 2,
                    PasswordConfiguration.ARGON2_PASSES)
                .encode(PASSWORD);

    assertThat(encoder.matches(PASSWORD, weaker)).isTrue();
    assertThat(encoder.upgradeEncoding(weaker)).isTrue();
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
  void combined_apiDown_allowsUnlistedPasswordAfterAskingTheApi() {
    RestClient.Builder client = RestClient.builder();
    MockRestServiceServer server = MockRestServiceServer.bindTo(client).build();
    // PASSWORD is random, so it is not on the bundled list and the API is asked about it.
    server
        .expect(requestTo(startsWith(PasswordConfiguration.HIBP_RANGE_API)))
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

  @Test
  void combined_apiTooSlow_givesUpAtTheTimeout_andAllowsUnlistedPassword() throws IOException {
    HttpServer slowApi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    slowApi.createContext(
        "/range/",
        exchange -> {
          try {
            Thread.sleep(PasswordConfiguration.HIBP_TIMEOUT.multipliedBy(3).toMillis());
            exchange.sendResponseHeaders(200, -1);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          } catch (IOException clientGone) {
            // The checker stopped waiting, which is what this test is about.
          } finally {
            exchange.close();
          }
        });
    slowApi.start();
    URI local = URI.create("http://127.0.0.1:%d".formatted(slowApi.getAddress().getPort()));
    // The real client, timeouts included, with each request sent to the slow stand-in.
    RestClient.Builder client =
        RestClient.builder()
            .requestFactory(PasswordConfiguration.requestFactory())
            .requestInterceptor((request, body, execution) ->
                execution.execute(
                    new HttpRequestWrapper(request) {
                      @Override
                      public URI getURI() {
                        return local.resolve(request.getURI().getRawPath());
                      }
                    },
                    body));
    CompromisedPasswordChecker checker =
        PasswordConfiguration.combined(
            new CommonPasswords(CommonPasswords.LIST),
            PasswordConfiguration.pwnedPasswords(client));
    try {
      long started = System.nanoTime();

      assertThat(checker.check(PASSWORD).isCompromised()).isFalse();
      assertThat(Duration.ofNanos(System.nanoTime() - started))
          .isBetween(
              PasswordConfiguration.HIBP_TIMEOUT.minusMillis(200),
              PasswordConfiguration.HIBP_TIMEOUT.multipliedBy(2));
    } finally {
      slowApi.stop(0);
    }
  }
}
