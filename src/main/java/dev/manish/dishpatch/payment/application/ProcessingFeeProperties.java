package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the job that flags missing processing fees runs (KAN-225).
 *
 * @param missingAfter how long after a payment Stripe may still report its processing fee before
 *     the payment is flagged for staff
 * @param batchSize the most payments one run flags per restaurant
 * @param interval how long the job waits between runs
 * @param enabled whether the job runs on its schedule
 */
@Validated
@ConfigurationProperties("dishpatch.processing-fees")
public record ProcessingFeeProperties(
    @NotNull @DefaultValue("PT48H") Duration missingAfter,
    @Positive @Max(1000) @DefaultValue("100") int batchSize,
    @NotNull @DefaultValue("PT1H") Duration interval,
    @DefaultValue("true") boolean enabled) {}
