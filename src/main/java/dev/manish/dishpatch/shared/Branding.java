package dev.manish.dishpatch.shared;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The platform's name as restaurants, guests and operators see it (KAN-337). The code, the database
 * and the deployment keep their own name, so a new public name is one setting.
 *
 * @param name the name; without a colon, which separates it from the account in an authenticator
 *     app's link
 */
@Validated
@ConfigurationProperties("dishpatch.branding")
public record Branding(
    @NotBlank @Size(max = 50) @Pattern(regexp = "[^:\\p{Cntrl}]*") String name) {}
