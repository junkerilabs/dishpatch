/**
 * Loyalty: the points ledger, members, tiers, rewards and campaigns, and the rules that work out
 * what an order earns and what points or a reward take off it (ADR 0002, ADR 0018). Orders and
 * payments call this module to earn, redeem and reverse points; it never listens to them. Other
 * modules use only this package; the layers below it are the module's own.
 */
package dev.manish.dishpatch.loyalty;
