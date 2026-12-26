package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Keeps the deployment's compose file passing every setting the application has no default for, or
 * a default on a developer's machine, so a staging or production start never fails on a setting the
 * host's {@code .env} could not reach, and no email links to localhost.
 */
class DeployComposeTest {

  /** {@code ${NAME}} or {@code ${NAME:}}: a setting with no default, or an empty one. */
  private static final Pattern NO_DEFAULT = Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*):?}");

  /** A setting whose default points at a developer's machine, such as a page emails link to. */
  private static final Pattern LOCAL_DEFAULT =
      Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*):[^}]*localhost[^}]*}");

  /**
   * Settings the application refuses to start without in the prod profile, or that would send
   * emails or Stripe to a developer's machine. The compose file must stop when one is unset ({@code
   * ${NAME:?...}}) rather than pass an empty value.
   */
  private static final List<String> REQUIRED =
      List.of(
          "DATABASE_USERNAME",
          "DATABASE_PASSWORD",
          "ACCESS_TOKEN_ISSUER",
          "TURNSTILE_SECRET_KEY",
          "TURNSTILE_SITE_KEY",
          "MAIL_HOST",
          "MAIL_FROM_ADDRESS",
          "SECRETS_KEYSET",
          "STRIPE_SECRET_KEY",
          "STRIPE_PUBLISHABLE_KEY",
          "STRIPE_WEBHOOK_SECRET",
          "STRIPE_CONNECT_WEBHOOK_SECRET",
          "STRIPE_ONBOARDING_RETURN_URL",
          "STRIPE_ONBOARDING_REFRESH_URL",
          "STRIPE_OAUTH_REDIRECT_URL",
          "PASSWORD_RESET_URL",
          "INVITATION_URL",
          "EMAIL_CHANGE_URL",
          "GUEST_ORDER_URL",
          "EMAIL_VERIFICATION_URL");

  /** The app service's block: from {@code app:} to the next service at the same indent. */
  private static final Pattern APP_SERVICE =
      Pattern.compile("(?ms)^  app:\\n(.*?)(?=^  [A-Za-z0-9_-]+:\\n|\\z)");

  /** A variable in the app service's environment block. */
  private static final Pattern PASSED = Pattern.compile("(?m)^ {6}([A-Z][A-Z0-9_]*):");

  @Test
  void deployCompose_passesEverySettingWithNoDefaultOrLocalDefault() throws IOException {
    Set<String> needed = new TreeSet<>();
    String application = Files.readString(Path.of("src/main/resources/application.yml"));
    collect(NO_DEFAULT, application, needed);
    collect(LOCAL_DEFAULT, application, needed);
    Set<String> passed = new TreeSet<>();
    collect(PASSED, appService(Files.readString(Path.of("deploy/compose.yaml"))), passed);

    assertThat(needed).contains("STRIPE_SECRET_KEY", "DATABASE_URL", "PASSWORD_RESET_URL");
    assertThat(passed).containsAll(needed);
  }

  /** The app service's CPU limit: {@code cpus: ${APP_CPUS:-<default>}}. */
  private static final Pattern CPUS = Pattern.compile("(?m)^ {4}cpus: \\$\\{APP_CPUS:-([0-9.]+)}$");

  /**
   * At half a CPU the app took longer to start than the health check waits (start_period plus its
   * retries), so every deploy and its rollback were reported unhealthy. The limit is a setting, and
   * its default leaves the app enough CPU to start in time.
   */
  @Test
  void deployCompose_givesTheAppAtLeastOneCpuByDefault() throws IOException {
    Matcher cpus = CPUS.matcher(appService(Files.readString(Path.of("deploy/compose.yaml"))));

    assertThat(cpus.find()).as("the app's cpus come from APP_CPUS with a default").isTrue();
    assertThat(Double.parseDouble(cpus.group(1))).isGreaterThanOrEqualTo(1.0);
  }

  @Test
  void deployCompose_stopsWhenRequiredSettingIsUnset() throws IOException {
    String app = appService(Files.readString(Path.of("deploy/compose.yaml")));

    assertThat(REQUIRED)
        .allSatisfy(name ->
            assertThat(app)
                .as("%s must be passed as ${%s:?...}", name, name)
                .contains("%s: ${%s:?".formatted(name, name)));
  }

  /**
   * A signing secret may be empty once the audience signs with a private key (KAN-183), so the
   * compose file stops only when it is missing; the application refuses an audience with neither.
   */
  @ParameterizedTest
  @ValueSource(strings = {"CUSTOMER", "STAFF", "OPERATOR"})
  void deployCompose_stopsWhenSigningSecretIsMissing(String audience) throws IOException {
    String app = appService(Files.readString(Path.of("deploy/compose.yaml")));
    String secrets = "ACCESS_TOKEN_%s_KEYS".formatted(audience);

    assertThat(app).contains("%s: ${%s?".formatted(secrets, secrets));
    assertThat(app).contains("ACCESS_TOKEN_%s_PRIVATE_KEYS: ".formatted(audience));
  }

  private static String appService(String compose) {
    Matcher matcher = APP_SERVICE.matcher(compose);
    assertThat(matcher.find()).as("deploy/compose.yaml has an app service").isTrue();
    return matcher.group(1);
  }

  private static void collect(Pattern pattern, String text, Set<String> into) {
    Matcher matcher = pattern.matcher(text);
    while (matcher.find()) {
      into.add(matcher.group(1));
    }
  }

  @Test
  void deployEnvExample_listsEverySettingTheComposeFileRequires() throws IOException {
    Set<String> required = new TreeSet<>();
    collect(
        Pattern.compile("\\$\\{([A-Z][A-Z0-9_]*):?\\?"),
        Files.readString(Path.of("deploy/compose.yaml")),
        required);
    Set<String> listed = new TreeSet<>();
    collect(
        Pattern.compile("(?m)^([A-Z][A-Z0-9_]*)="),
        Files.readString(Path.of("deploy/.env.example")),
        listed);

    assertThat(required).contains("GUEST_ORDER_URL");
    assertThat(listed).containsAll(required);
  }
}
