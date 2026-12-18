/**
 * Support for incoming webhooks, whose senders sign the exact bytes they send.
 *
 * <p>A webhook controller lives in its module's {@code api.webhook} package and takes the body as
 * {@code @RequestBody byte[]}, so the signature is checked over the bytes as they arrived, before
 * anything parses them. Only webhook controllers read raw bodies, and they read nothing else; an
 * architecture rule checks both. A webhook that needs a larger body than the default gets its own
 * entry under {@code dishpatch.http.request-body.routes}.
 */
package dev.manish.dishpatch.shared.webhook;
