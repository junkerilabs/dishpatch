package dev.manish.dishpatch.identity.infrastructure;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.password.HaveIBeenPwnedRestApiPasswordChecker;
import org.springframework.web.client.RestClient;

/**
 * Password hashing and the leaked-password check, all from Spring Security.
 *
 * <p>Hashes are stored with a scheme prefix ({@code {argon2id}...}), so hashes of an older scheme
 * still verify and are rehashed on the next sign-in through Spring Security's {@code
 * UserDetailsPasswordService} support.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordConfiguration {

  /** The scheme id new hashes are stored under. */
  static final String CURRENT_SCHEME = "argon2id";

  /** The scheme id of hashes made before Argon2id (KAN-189). */
  static final String BCRYPT_SCHEME = "bcrypt";

  /** The bcrypt cost factor: 2^12 rounds. */
  static final int BCRYPT_STRENGTH = 12;

  /**
   * The heap one Argon2id hash fills, 19 MiB: OWASP's recommended setting, with {@link
   * #ARGON2_PASSES} passes. Hashing never waits, so a virtual thread keeps its carrier until it is
   * done and no more hashes run at once than the application has CPUs: 38 MiB on two. That fits the
   * smallest container too (docs/operations/container-image.md).
   */
  static final int ARGON2_MEMORY_KIB = 19 * 1024;

  /** How many times Argon2id goes over its memory. */
  static final int ARGON2_PASSES = 2;

  /** One lane, as OWASP recommends: Bouncy Castle would compute more one after the other. */
  static final int ARGON2_LANES = 1;

  private static final int ARGON2_SALT_BYTES = 16;
  private static final int ARGON2_HASH_BYTES = 32;

  /**
   * The Have I Been Pwned range API, which Spring Security's checker calls with a 5-character
   * prefix.
   */
  static final String HIBP_RANGE_API = "https://api.pwnedpasswords.com/range/";

  /** How long the leaked-password check waits for Have I Been Pwned to connect or answer. */
  static final Duration HIBP_TIMEOUT = Duration.ofSeconds(2);

  /**
   * Hashes new passwords with Argon2id and verifies bcrypt hashes made before it (KAN-189).
   *
   * <p>{@code PasswordEncoderFactories.createDelegatingPasswordEncoder()} would hash with bcrypt
   * and also accept legacy schemes such as {@code {noop}}, so the encoder lists these two only. A
   * hash with no prefix is checked as bcrypt. {@code upgradeEncoding} reports every bcrypt hash,
   * and Argon2id hashes with weaker settings, for rehashing.
   *
   * @return the encoder
   */
  @Bean
  PasswordEncoder passwordEncoder() {
    BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(BCRYPT_STRENGTH);
    Argon2PasswordEncoder argon2 =
        new Argon2PasswordEncoder(
            ARGON2_SALT_BYTES, ARGON2_HASH_BYTES, ARGON2_LANES, ARGON2_MEMORY_KIB, ARGON2_PASSES);
    DelegatingPasswordEncoder encoder =
        new DelegatingPasswordEncoder(
            CURRENT_SCHEME, Map.of(CURRENT_SCHEME, argon2, BCRYPT_SCHEME, bcrypt));
    encoder.setDefaultPasswordEncoderForMatches(bcrypt);
    return encoder;
  }

  /**
   * Refuses a password found in the bundled common-password list or in Have I Been Pwned.
   *
   * <p>The bundled list is checked first: it needs no network, so a very common password never
   * leaves the application, and it is the backup when Have I Been Pwned cannot be reached (Spring
   * Security's checker logs the failure and lets the password through). Only the first 5 characters
   * of the password's SHA-1 hash are sent, with response padding on so the answer's size reveals
   * nothing.
   *
   * @return the checker
   */
  @Bean
  CompromisedPasswordChecker compromisedPasswordChecker() {
    return combined(
        new CommonPasswords(CommonPasswords.LIST),
        pwnedPasswords(RestClient.builder().requestFactory(requestFactory())));
  }

  /**
   * Builds Spring Security's Have I Been Pwned checker on the given client builder.
   *
   * @param client the builder the checker's client is made from
   * @return the checker
   */
  static CompromisedPasswordChecker pwnedPasswords(RestClient.Builder client) {
    HaveIBeenPwnedRestApiPasswordChecker checker = new HaveIBeenPwnedRestApiPasswordChecker();
    checker.setRestClient(
        client.baseUrl(HIBP_RANGE_API).defaultHeader("Add-Padding", "true").build());
    return checker;
  }

  /**
   * Treats a password as compromised when the first checker says so, else asks the second.
   *
   * @param local the check that needs no network
   * @param remote the online check
   * @return the combined check
   */
  static CompromisedPasswordChecker combined(
      CompromisedPasswordChecker local, CompromisedPasswordChecker remote) {
    return password ->
        local.check(password).isCompromised()
            ? new CompromisedPasswordDecision(true)
            : remote.check(password);
  }

  /**
   * Builds the HTTP client for the Pwned Passwords API with short connect and read timeouts, so a
   * slow API cannot hold up sign-up or a password change.
   *
   * @return the request factory
   */
  static JdkClientHttpRequestFactory requestFactory() {
    JdkClientHttpRequestFactory factory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder().connectTimeout(HIBP_TIMEOUT).build());
    factory.setReadTimeout(HIBP_TIMEOUT);
    return factory;
  }
}
