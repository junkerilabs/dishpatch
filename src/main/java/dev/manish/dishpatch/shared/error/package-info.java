/**
 * The error model every module shares: error codes, domain exceptions and RFC 9457 problem details.
 *
 * <p>A module declares its codes in an enum that implements {@link
 * dev.manish.dishpatch.shared.error.ErrorCode}, registers the enum with an {@link
 * dev.manish.dishpatch.shared.error.ErrorCodeSet} bean, and throws subclasses of {@link
 * dev.manish.dishpatch.shared.error.DomainException}. The global handler turns them into problem
 * details, and the catalogue of every code is published in the OpenAPI document.
 */
package dev.manish.dishpatch.shared.error;
