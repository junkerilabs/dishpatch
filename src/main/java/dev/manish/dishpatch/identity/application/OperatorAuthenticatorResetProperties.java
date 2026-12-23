package dev.manish.dishpatch.identity.application;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Whose authenticator the break-glass command resets (KAN-243).
 *
 * @param email the operator's email
 */
@Validated
@ConfigurationProperties("dishpatch.operator-reset")
public record OperatorAuthenticatorResetProperties(@NotBlank @Email String email) {}
