package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.TlsMode;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.core.style.ToStringCreator;

/**
 * A restaurant's SMTP account as entered by its staff.
 *
 * @param host the SMTP server's host name
 * @param port the SMTP server's port, 1 to 65535
 * @param tlsMode how the connection is protected
 * @param username the account to sign in with; empty when the server needs no sign-in
 * @param password the new password; empty keeps the stored one
 * @param fromAddress the sender address
 * @param fromName the sender name shown to recipients
 */
public record SaveMailSettings(
    @NotBlank @Size(max = 253) @Pattern(regexp = "[^\\p{Cntrl}\\s]*") String host,
    @Min(1) @Max(65_535) int port,
    @NotNull TlsMode tlsMode,
    @NotNull @Size(max = 320) @Pattern(regexp = "[^\\p{Cntrl}]*") String username,
    @NotNull @Size(max = 1024) String password,
    @NotBlank @Email @Size(max = 320) String fromAddress,
    @NotBlank @Size(max = 100) @Pattern(regexp = "[^\\p{Cntrl}]*") String fromName) {

  /** Leaves the password out, so it never reaches a log or an error report. */
  @Override
  public String toString() {
    return new ToStringCreator(this)
        .append("host", host)
        .append("port", port)
        .append("tlsMode", tlsMode)
        .toString();
  }
}
