package dev.manish.dishpatch.payment.domain;

import java.net.URI;
import java.time.Instant;

/**
 * A single-use link to Stripe's hosted onboarding for a location's connected account (KAN-214).
 *
 * @param url where to send the owner
 * @param expiresAt when it stops working
 */
public record OnboardingLink(URI url, Instant expiresAt) {}
