package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.event.AuthorizationDeniedEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(OutputCaptureExtension.class)
class AuthorizationDeniedLoggerTest {

  private final AuthorizationDeniedLogger logger = new AuthorizationDeniedLogger();

  @Test
  void onDenied_sourceThatIsNeitherRequestNorMethod_isNamedByItsType(CapturedOutput output) {
    Authentication caller =
        UsernamePasswordAuthenticationToken.authenticated(
            TestData.email(), null, List.of(new SimpleGrantedAuthority("ROLE_STAFF")));

    logger.onDenied(
        new AuthorizationDeniedEvent<>(() -> caller, "report", new AuthorizationDecision(false)));

    assertThat(output).contains("with [ROLE_STAFF] on String");
  }

  @Test
  void onDenied_noCaller_isNotWarned(CapturedOutput output) {
    logger.onDenied(
        new AuthorizationDeniedEvent<>(() -> null, "report", new AuthorizationDecision(false)));

    assertThat(output).doesNotContain("Authorization denied for null");
  }
}
