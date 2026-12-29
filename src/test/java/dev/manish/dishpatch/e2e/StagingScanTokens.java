package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.AuthenticatorApp;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Signs in to staging as the rehearsal restaurant's owner or as the platform operator, as {@code
 * STAGING_SCAN_AS} says, and writes the access token to an owner-only file for the security scan
 * (KAN-198, docs/operations/security-scanning.md). The deploy workflow's scan job runs it on the
 * staging runner just before each scan, so the 15-minute token outlasts the scan. It runs only
 * where {@code STAGING_URL} is set, and its name matches neither test pattern, so ordinary builds
 * never run it.
 *
 * <p>The operator must already have set up the authenticator: this never sets one up, since a new
 * one made here would be lost when the run ends.
 */
@EnabledIfEnvironmentVariable(named = StagingSettings.URL_KEY, matches = ".+")
class StagingScanTokens {

  /** Names the variable that says who to sign in as: {@code owner} or {@code operator}. */
  static final String SCAN_AS_KEY = "STAGING_SCAN_AS";

  /** Names the variable that holds the path of the file to write. */
  static final String TOKEN_FILE_KEY = "STAGING_SCAN_TOKEN_FILE";

  @Test
  void signsIn_andWritesTheAccessToken() throws IOException {
    StagingSettings.Scan settings = StagingSettings.scan(System.getenv());
    String who = System.getenv(SCAN_AS_KEY);
    String file = System.getenv(TOKEN_FILE_KEY);
    assertThat(who).as("%s", SCAN_AS_KEY).isIn("owner", "operator");
    assertThat(file).as("%s is set", TOKEN_FILE_KEY).isNotBlank();
    RestTestClient client =
        RestTestClient.bindToServer(new JdkClientHttpRequestFactory())
            .baseUrl(settings.baseUrl().toString())
            .build();
    ApiSession session = new ApiSession(client, settings.tenantSlug());
    session.useTurnstileToken(StagingSettings.TURNSTILE_TEST_RESPONSE);
    String token;
    if ("owner".equals(who)) {
      token = session.signIn(settings.ownerEmail(), settings.ownerPassword());
    } else {
      session.useAuthenticator(new AuthenticatorApp(settings.operatorTotpKey()));
      token =
          session.signInAsEnrolledOperator(settings.operatorEmail(), settings.operatorPassword());
    }

    Path path = Path.of(file);
    Files.deleteIfExists(path);
    Files.createFile(
        path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    Files.writeString(path, token, StandardCharsets.UTF_8);
  }
}
