package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the job that registers storefront host names at Stripe runs.
 *
 * @param interval how long the job waits between runs, so how soon a new host gets Apple Pay
 * @param enabled whether the job runs on its schedule
 */
@Validated
@ConfigurationProperties("dishpatch.payment-domains")
public record PaymentDomainProperties(
    @NotNull @DefaultValue("PT1H") Duration interval, @DefaultValue("true") boolean enabled) {}
