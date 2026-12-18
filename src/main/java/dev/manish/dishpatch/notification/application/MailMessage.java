package dev.manish.dishpatch.notification.application;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.core.style.ToStringCreator;

/**
 * One email to send.
 *
 * @param to the recipient's address
 * @param subject the subject line
 * @param template the template name under {@code templates/mail/}, without extension: {@code
 *     <name>.html} is the HTML part and {@code <name>.txt} the plain-text part
 * @param variables the values the templates read; {@code brandName} is added by the mailer
 */
public record MailMessage(
    @NotBlank @Email @Size(max = 320) String to,
    @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\p{Cntrl}]*") String subject,
    @NotBlank @Pattern(regexp = "[a-z0-9]+(?:-[a-z0-9]+)*") String template,
    @NotNull Map<String, Object> variables) {

  /** Keeps the variables immutable. */
  public MailMessage {
    variables = variables == null ? null : Map.copyOf(variables);
  }

  /** Leaves the recipient and the variables out, which can hold personal data. */
  @Override
  public String toString() {
    return new ToStringCreator(this).append("template", template).toString();
  }
}
