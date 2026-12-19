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
 * Email change settings under {@code dishpatch.identity.email-change}.
 *
 * @param url the web app page that confirms the new address; the email links to it with the token
 *     in a {@code token} query parameter
 * @param tokenTimeToLive how long a confirmation link works
 */
@Validated
@ConfigurationProperties("dishpatch.identity.email-change")
public record EmailChangeProperties(
    @NotNull URI url,
    @NotNull @DurationMin(minutes = 15) @DurationMax(days = 7) @DefaultValue("24h")
        Duration tokenTimeToLive) {}
