/**
 * Shared input rules: Bean Validation constraints for values every module accepts (slugs, phone
 * numbers, money, time ranges) and the trimming applied to request strings.
 *
 * <p>Request DTOs combine these with the standard constraints. Every string field of a request DTO
 * has an upper length, either from {@code @Size} or from a constraint marked {@link
 * dev.manish.dishpatch.shared.validation.BoundedLength} (ArchUnit checks this).
 */
package dev.manish.dishpatch.shared.validation;
