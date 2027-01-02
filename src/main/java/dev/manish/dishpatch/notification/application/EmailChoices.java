package dev.manish.dishpatch.notification.application;

/**
 * Which optional emails a customer gets.
 *
 * @param orderUpdates updates on an order after its confirmation (KAN-106); on until they turn them
 *     off
 * @param marketingEmails the restaurant's offers and news (KAN-69); off until they agree to them
 */
public record EmailChoices(boolean orderUpdates, boolean marketingEmails) {}
