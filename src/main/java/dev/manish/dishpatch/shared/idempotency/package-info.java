/**
 * Idempotency keys for requests that must never run twice, such as placing an order or starting a
 * payment. A client sends an {@code Idempotency-Key} header; a retry with the same key and body
 * gets the first response back instead of a second order or charge.
 */
package dev.manish.dishpatch.shared.idempotency;
