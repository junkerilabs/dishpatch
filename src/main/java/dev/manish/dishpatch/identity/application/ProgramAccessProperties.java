package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings for programs from outside, under {@code dishpatch.identity.program-access} (KAN-372).
 *
 * @param approvalPage the web page where a person signs in and approves a program, such as {@code
 *     https://app.example.com/connect}; empty switches the whole feature off
 */
@Validated
@ConfigurationProperties("dishpatch.identity.program-access")
public record ProgramAccessProperties(
    @DefaultValue("")
        @Pattern(
            regexp = "|(https://[a-z0-9.-]+|http://localhost)(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?",
            message =
                "must be an https page without a query, such as https://app.example.com/connect")
        String approvalPage) {

  /** How long a program has to exchange its code. */
  static final Duration CODE_TIME_TO_LIVE = Duration.ofMinutes(5);

  /** How long an access token works, also after its connection was taken back. */
  static final Duration ACCESS_TOKEN_TIME_TO_LIVE = Duration.ofMinutes(15);

  /** How long a program stays connected without being used. */
  static final Duration REFRESH_TOKEN_TIME_TO_LIVE = Duration.ofDays(30);

  /**
   * The longest a program stays connected, however much it is used, before a person approves it
   * again.
   */
  static final Duration LONGEST_SESSION = Duration.ofDays(90);

  /** How long it can be looked up what a program asked for (KAN-399). */
  static final Duration CALLS_KEPT = Duration.ofDays(90);

  /** How long a program nobody is connected to stays registered. */
  static final Duration UNUSED_PROGRAM_TIME_TO_LIVE = Duration.ofDays(30);

  /**
   * Whether this installation can connect outside programs.
   *
   * @return true when it has an approval page
   */
  public boolean isAvailable() {
    return !approvalPage.isBlank();
  }
}
