/**
 * In-process caching with Spring's cache abstraction and Caffeine (ADR 0006). Entries are kept per
 * tenant; there is no shared cache server.
 */
package dev.manish.dishpatch.shared.cache;
