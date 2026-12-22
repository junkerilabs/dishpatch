package dev.manish.dishpatch.identity.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Sign-in settings under {@code dishpatch.identity.sign-in}.
 *
 * @param lockout when wrong passwords lock an account
 * @param refreshTokenTimeToLive how long a refresh token stays valid
 * @param refreshTokenReuseGrace how long after a refresh the old token is still exchanged instead
 *     of ending the session, so two tabs refreshing at the same moment both stay signed in
 * @param customerAbsoluteSessionTimeToLive the longest a customer session family can live however
 *     actively it refreshes, forcing a full sign-in after it (KAN-250)
 * @param staffAbsoluteSessionTimeToLive the same cap for staff, much shorter (KAN-250)
 */
@Validated
@ConfigurationProperties("dishpatch.identity.sign-in")
public record SignInProperties(
    @Valid @NotNull @DefaultValue Lockout lockout,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 90) @DefaultValue("30d")
        Duration refreshTokenTimeToLive,
    @NotNull @DurationMax(minutes = 1) @DefaultValue("10s") Duration refreshTokenReuseGrace,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 90) @DefaultValue("30d")
        Duration customerAbsoluteSessionTimeToLive,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 30) @DefaultValue("7d")
        Duration staffAbsoluteSessionTimeToLive) {

  /**
   * Settings with the default absolute session caps, for callers that do not set them.
   *
   * @param lockout when wrong passwords lock an account
   * @param refreshTokenTimeToLive how long a refresh token stays valid
   * @param refreshTokenReuseGrace the parallel-refresh grace window
   */
  public SignInProperties(
      Lockout lockout, Duration refreshTokenTimeToLive, Duration refreshTokenReuseGrace) {
    this(
        lockout,
        refreshTokenTimeToLive,
        refreshTokenReuseGrace,
        Duration.ofDays(30),
        Duration.ofDays(7));
  }

  /**
   * Account lockout after wrong passwords.
   *
   * @param threshold wrong passwords in a row that start the first lock
   * @param firstLock how long the first lock lasts; each further wrong password doubles it
   * @param maxLock the longest lock
   */
  public record Lockout(
      @Min(3) @Max(20) @DefaultValue("5") int threshold,
      @NotNull @DurationMin(seconds = 1) @DefaultValue("1m") Duration firstLock,
      @NotNull @DurationMin(seconds = 1) @DurationMax(days = 1) @DefaultValue("1h")
          Duration maxLock) {}
}
