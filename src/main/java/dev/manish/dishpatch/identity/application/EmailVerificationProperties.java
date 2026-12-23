package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Email verification settings under {@code dishpatch.identity.email-verification} (KAN-241). A new
 * customer confirms their address with a single-use link before they can order, save addresses or
 * use loyalty; an account nobody confirms is removed after a while.
 *
 * @param url the web app page that confirms the address; the email links to it with the token in a
 *     {@code token} query parameter
 * @param tokenTimeToLive how long a verification link works
 * @param unverifiedAccountLifetime how long an unconfirmed customer account is kept before the
 *     nightly cleanup removes it
 */
@Validated
@ConfigurationProperties("dishpatch.identity.email-verification")
public record EmailVerificationProperties(
    @NotNull URI url,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 7) @DefaultValue("48h")
        Duration tokenTimeToLive,
    @NotNull @DurationMin(days = 1) @DurationMax(days = 90) @DefaultValue("7d")
        Duration unverifiedAccountLifetime) {}
