package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Keeps the deployment's compose file passing every setting the application has no default for, so
 * a staging or production start never fails on a setting the host's {@code .env} could not reach.
 */
class DeployComposeTest {

  /** {@code ${NAME}} or {@code ${NAME:}}: a setting with no default, or an empty one. */
  private static final Pattern NO_DEFAULT = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*):?}");

  /** A variable in the app service's environment block. */
  private static final Pattern PASSED = Pattern.compile("(?m)^ {6}([A-Z][A-Z0-9_]*):");

  @Test
  void deployCompose_passesEverySettingThatHasNoDefault() throws IOException {
    Set<String> needed = new TreeSet<>();
    collect(NO_DEFAULT, Files.readString(Path.of("src/main/resources/application.yml")), needed);
    Set<String> passed = new TreeSet<>();
    collect(PASSED, appService(Files.readString(Path.of("deploy/compose.yaml"))), passed);

    assertThat(needed).contains("STRIPE_SECRET_KEY", "DATABASE_URL");
    assertThat(passed).containsAll(needed);
  }

  private static String appService(String compose) {
    int start = compose.indexOf("\n  app:\n");
    int end = compose.indexOf("\n  postgres:\n", start);
    assertThat(start).isNotNegative();
    assertThat(end).isGreaterThan(start);
    return compose.substring(start, end);
  }

  private static void collect(Pattern pattern, String text, Set<String> into) {
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      into.add(matcher.group(1));
    }
  }
}
