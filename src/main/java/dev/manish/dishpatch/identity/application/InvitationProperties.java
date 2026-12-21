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
 * Staff invitation settings under {@code dishpatch.identity.invitations}. An invitation is a
 * password reset link with a longer life: the invited person chooses a password on the page it
 * links to, which sends the token to the reset endpoint.
 *
 * @param url the web app page that takes the password; the email links to it with the token in a
 *     {@code token} query parameter
 * @param tokenTimeToLive how long an invitation link works
 */
@Validated
@ConfigurationProperties("dishpatch.identity.invitations")
public record InvitationProperties(
    @NotNull URI url,
    @NotNull @DurationMin(hours = 1) @DurationMax(days = 14) @DefaultValue("7d")
        Duration tokenTimeToLive) {}
