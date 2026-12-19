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
 * Password reset settings under {@code dishpatch.identity.password-reset}.
 *
 * @param url the web app page that takes the new password; the email links to it with the token in
 *     a {@code token} query parameter
 * @param tokenTimeToLive how long a reset link works
 * @param maxEmailsPerHour how many reset emails one account gets in an hour; further requests are
 *     answered the same way but send nothing
 */
@Validated
@ConfigurationProperties("dishpatch.identity.password-reset")
public record PasswordResetProperties(
    @NotNull URI url,
    @NotNull @DurationMin(minutes = 5) @DurationMax(hours = 24) @DefaultValue("30m")
        Duration tokenTimeToLive,
    @Min(1) @Max(20) @DefaultValue("3") int maxEmailsPerHour) {}
