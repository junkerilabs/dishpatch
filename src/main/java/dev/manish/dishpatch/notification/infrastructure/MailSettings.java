package dev.manish.dishpatch.notification.infrastructure;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Platform mail settings beyond the system SMTP server itself, which Spring Boot reads from {@code
 * spring.mail.*}.
 *
 * <p>Restaurants' SMTP passwords are encrypted with the shared secret key set ({@code
 * SecretCipher}), which supports key rotation.
 *
 * @param fromAddress the sender address of platform mail and of restaurants without their own
 *     account
 * @param fromName the sender name of that mail, also the brand name in its templates
 * @param allowUnsafeTenantServers whether a restaurant's account may use an unencrypted connection
 *     or a server on a private network; only for local development and tests
 */
@Validated
@ConfigurationProperties("dishpatch.mail")
public record MailSettings(
    @NotBlank @Email String fromAddress,
    @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}]*") String fromName,
    @DefaultValue("false") boolean allowUnsafeTenantServers) {}
