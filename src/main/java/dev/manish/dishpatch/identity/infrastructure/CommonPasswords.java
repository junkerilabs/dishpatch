package dev.manish.dishpatch.identity.infrastructure;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.security.authentication.password.CompromisedPasswordChecker;
import org.springframework.security.authentication.password.CompromisedPasswordDecision;

/**
 * Checks a password against the bundled list of common passwords, ignoring case. It needs no
 * network, so it still works when the Have I Been Pwned API cannot be reached.
 */
final class CommonPasswords implements CompromisedPasswordChecker {

  /** The bundled list: one password per line, lower case; lines starting with # are comments. */
  static final Resource LIST = new ClassPathResource("identity/common-passwords.txt");

  private final Set<String> passwords;

  /**
   * Loads the list.
   *
   * @param list one password per line
   */
  CommonPasswords(Resource list) {
    try (BufferedReader reader =
        new BufferedReader(new InputStreamReader(list.getInputStream(), StandardCharsets.UTF_8))) {
      passwords =
          reader
              .lines()
              .filter(line -> !line.isBlank() && !line.startsWith("#"))
              .map(line -> line.toLowerCase(Locale.ROOT))
              .collect(Collectors.toUnmodifiableSet());
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the common-password list " + list, e);
    }
    if (passwords.isEmpty()) {
      throw new IllegalStateException("The common-password list " + list + " is empty");
    }
  }

  @Override
  public CompromisedPasswordDecision check(String password) {
    return new CompromisedPasswordDecision(
        password != null && passwords.contains(password.toLowerCase(Locale.ROOT)));
  }
}
