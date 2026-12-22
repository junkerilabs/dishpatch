package dev.manish.dishpatch.payment.infrastructure;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Where Stripe's hosted onboarding sends a restaurant owner back to (KAN-214). Both are pages of
 * the admin app; the location's id is added as the {@code location} query parameter.
 *
 * @param onboardingReturnUrl where the owner lands when they leave onboarding, finished or not
 * @param onboardingRefreshUrl where the owner lands when their link expired or was already used, so
 *     the page can ask for a new one
 */
@Validated
@ConfigurationProperties("dishpatch.stripe.connect")
public record StripeConnectProperties(
    @NotNull URI onboardingReturnUrl, @NotNull URI onboardingRefreshUrl) {}
