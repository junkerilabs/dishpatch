package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How the abandoned order job runs (KAN-108).
 *
 * @param after how long an online order may wait for its payment before it counts as abandoned; 12
 *     hours, as in the legacy system
 * @param afterHolding the same for an order that keeps something from other customers, a catering
 *     place or a coupon use (KAN-329); 30 minutes, the shortest Stripe gives its own checkout page
 * @param batchSize the most orders one run checks per restaurant
 * @param interval how long the job waits between runs
 * @param enabled whether the job runs on its schedule; tests that measure their own queries turn it
 *     off and run the sweep themselves
 */
@Validated
@ConfigurationProperties("dishpatch.abandoned-orders")
public record AbandonedOrderProperties(
    @NotNull @DefaultValue("PT12H") Duration after,
    @NotNull @DefaultValue("PT30M") Duration afterHolding,
    @Positive @Max(1000) @DefaultValue("100") int batchSize,
    @NotNull @DefaultValue("PT5M") Duration interval,
    @DefaultValue("true") boolean enabled) {}
