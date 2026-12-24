/**
 * Pictures uploaded straight from the browser to a bucket at any S3-compatible provider (KAN-82,
 * KAN-317): signed uploads, a check of each uploaded file before it is attached, and deletes of
 * replaced pictures. Modules attach the pictures to their own records.
 */
package dev.manish.dishpatch.shared.media;
