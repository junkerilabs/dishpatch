package dev.manish.dishpatch.payment.application;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How long a finished Stripe event keeps its stored payload (KAN-260).
 *
 * @param retention after this long past finishing, the payload is emptied; the event row itself,
 *     with its type, status and times, stays for reconciliation
 */
@Validated
@ConfigurationProperties("dishpatch.stripe-events")
public record StripeEventRetentionProperties(@NotNull @DefaultValue("90d") Duration retention) {}
