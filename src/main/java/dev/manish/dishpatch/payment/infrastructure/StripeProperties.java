package dev.manish.dishpatch.payment.infrastructure;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * How calls to Stripe behave, the same for every location (KAN-110).
 *
 * @param connectTimeout the longest wait to open a connection
 * @param readTimeout the longest wait for an answer
 * @param maxNetworkRetries how many times the SDK retries a call that failed on the network; it
 *     reuses the call's idempotency key, so a retried charge is never taken twice
 * @param clientTtl how long a location's client is kept before its keys are read again, so a key
 *     changed on another instance takes effect within this time
 * @param apiBase where Stripe's API is, or empty for Stripe's own address; tests point it at a stub
 */
@Validated
@ConfigurationProperties("dishpatch.stripe")
public record StripeProperties(
    @NotNull Duration connectTimeout,
    @NotNull Duration readTimeout,
    @Min(0) @Max(5) int maxNetworkRetries,
    @NotNull Duration clientTtl,
    String apiBase) {}
