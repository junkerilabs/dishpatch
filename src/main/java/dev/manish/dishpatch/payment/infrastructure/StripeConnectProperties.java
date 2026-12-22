package dev.manish.dishpatch.payment.infrastructure;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Where Stripe sends a restaurant owner back to (KAN-214, KAN-220). All are pages of the admin app.
 *
 * @param onboardingReturnUrl where the owner lands when they leave hosted onboarding, finished or
 *     not; the location's id is added as the {@code location} query parameter
 * @param onboardingRefreshUrl where the owner lands when their onboarding link expired or was
 *     already used, so the page can ask for a new one
 * @param oauthRedirectUrl where Stripe sends the owner back after connecting an existing account,
 *     with the code and state; it must be registered under Connect settings > Redirects
 * @param oauthStateLifetime how long the owner has to finish on Stripe's page
 */
@Validated
@ConfigurationProperties("dishpatch.stripe.connect")
public record StripeConnectProperties(
    @NotNull URI onboardingReturnUrl,
    @NotNull URI onboardingRefreshUrl,
    @NotNull URI oauthRedirectUrl,
    @NotNull @DefaultValue("PT15M") Duration oauthStateLifetime) {}
