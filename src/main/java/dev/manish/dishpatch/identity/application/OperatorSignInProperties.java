package dev.manish.dishpatch.identity.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Platform operators' sign-in settings (KAN-155): a stricter lockout and shorter sessions than
 * tenant users get. The reuse grace window is the tenant users' one.
 *
 * @param lockout when wrong passwords lock the account
 * @param refreshTokenTimeToLive how long a session lasts without a refresh
 * @param absoluteSessionTimeToLive the longest an operator session family can live however actively
 *     it refreshes, forcing a full sign-in with both factors after it (KAN-250)
 */
@Validated
@ConfigurationProperties("dishpatch.identity.operator-sign-in")
public record OperatorSignInProperties(
    @Valid @NotNull SignInProperties.Lockout lockout,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 1) @DefaultValue("8h")
        Duration refreshTokenTimeToLive,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 7) @DefaultValue("12h")
        Duration absoluteSessionTimeToLive) {

  /**
   * Settings with the default absolute session cap, for callers that do not set it.
   *
   * @param lockout when wrong passwords lock the account
   * @param refreshTokenTimeToLive how long a session lasts without a refresh
   */
  public OperatorSignInProperties(
      SignInProperties.Lockout lockout, Duration refreshTokenTimeToLive) {
    this(lockout, refreshTokenTimeToLive, Duration.ofHours(12));
  }
}
