/**
 * Loyalty's entities and its rules engine. The rules are pure: they work on snapshots the caller
 * loads and do no I/O, so a quote and the saved order always agree.
 */
package dev.manish.dishpatch.loyalty.domain;
