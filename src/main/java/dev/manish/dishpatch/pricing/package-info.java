/**
 * Pricing: the one calculator for subtotals, discounts, fees, tax, tips and totals (ADR 0002, ADR
 * 0017). It is pure and depends on no other module; callers pass in prices and location charges and
 * store the breakdown it returns.
 */
package dev.manish.dishpatch.pricing;
