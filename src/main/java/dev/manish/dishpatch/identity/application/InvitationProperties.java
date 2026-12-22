package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Staff invitation settings under {@code dishpatch.identity.invitations}. An invitation is a
 * password reset link with a longer life: the invited person chooses a password on the page it
 * links to, which sends the token to the reset endpoint.
 *
 * @param url the web app page that takes the password; the email links to it with the token in a
 *     {@code token} query parameter
 * @param tokenTimeToLive how long an invitation link works
 * @param maxPerDay the most invitation emails one restaurant sends in a day (KAN-252)
 * @param maxResendsPerHour the most times one pending invitation is resent in an hour (KAN-252)
 */
@Validated
@ConfigurationProperties("dishpatch.identity.invitations")
public record InvitationProperties(
    @NotNull URI url,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 14) @DefaultValue("7d")
        Duration tokenTimeToLive,
    @Min(1) @Max(1000) @DefaultValue("50") int maxPerDay,
    @Min(1) @Max(20) @DefaultValue("3") int maxResendsPerHour) {

  /**
   * Settings with the default invitation caps.
   *
   * @param url the invitation page
   * @param tokenTimeToLive how long an invitation link works
   */
  public InvitationProperties(URI url, Duration tokenTimeToLive) {
    this(url, tokenTimeToLive, 50, 3);
  }
}
