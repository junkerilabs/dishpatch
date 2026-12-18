/**
 * Health reporting that runs outside the Spring application.
 *
 * <p>The health endpoints themselves are Spring Boot Actuator, configured in {@code
 * application.yml}. This package holds what the container runtime needs to call them.
 */
package dev.manish.dishpatch.shared.health;
