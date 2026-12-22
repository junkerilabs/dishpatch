package dev.manish.dishpatch.shared.integration;

/**
 * A third-party service the platform talks to. Adding a provider needs code for it anyway, so the
 * list lives here and in a database CHECK rather than in a table. Its keys are the platform's own
 * configuration, never a location's (ADR 0019).
 */
public enum IntegrationProvider {

  /** Card payments through each location's Stripe connected account (KAN-213). */
  STRIPE
}
