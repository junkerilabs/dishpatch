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
 * <p>The encryption key and salt protect restaurants' SMTP passwords at rest (Spring Security's
 * AES-256-GCM encryptor). Losing or changing either makes the stored passwords unreadable, so each
 * restaurant would have to enter its password again. There is no key rotation yet; it comes when a
 * second encrypted setting needs it.
 *
 * @param fromAddress the sender address of platform mail and of restaurants without their own
 *     account
 * @param fromName the sender name of that mail, also the brand name in its templates
 * @param settingsEncryptionKey the secret the encryption key is derived from, at least 32
 *     characters ({@code openssl rand -base64 48})
 * @param settingsEncryptionSalt a hex salt of at least 8 bytes ({@code openssl rand -hex 16})
 * @param allowUnsafeTenantServers whether a restaurant's account may use an unencrypted connection
 *     or a server on a private network; only for local development and tests
 */
@Validated
@ConfigurationProperties("dishpatch.mail")
public record MailSettings(
    @NotBlank @Email String fromAddress,
    @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}]*") String fromName,
    @NotBlank @Size(min = 32) String settingsEncryptionKey,
    @NotBlank @Pattern(regexp = "(?:[0-9a-fA-F]{2}){8,}+") String settingsEncryptionSalt,
    @DefaultValue("false") boolean allowUnsafeTenantServers) {

  /** Leaves the key and salt out, so they never reach a log or an error report. */
  @Override
  public String toString() {
    return "MailSettings[fromAddress="
        + fromAddress
        + ", fromName="
        + fromName
        + ", allowUnsafeTenantServers="
        + allowUnsafeTenantServers
        + "]";
  }
}
