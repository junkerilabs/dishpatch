package dev.manish.dishpatch.notification.application;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;

/**
 * One email to send.
 *
 * @param to the recipient's address
 * @param subject the subject line
 * @param template the template name under {@code templates/mail/}, without extension: {@code
 *     <name>.html} is the HTML part and {@code <name>.txt} the plain-text part
 * @param variables the values the templates read; {@code brandName} is added by the mailer
 * @param replyTo where replies go, or {@code null} for the sender's own address
 */
public record MailMessage(
    @NotBlank @Email @Size(max = 320) String to,
    @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\p{Cntrl}]*") String subject,
    @NotBlank @Pattern(regexp = "[a-z0-9]++(?:-[a-z0-9]++)*+") String template,
    @NotNull Map<String, Object> variables,
    @Email @Size(max = 320) String replyTo) {

  /** Keeps the variables immutable. */
  public MailMessage {
    variables = variables == null ? null : Map.copyOf(variables);
  }

  /**
   * One email whose replies go to the sender.
   *
   * @param to the recipient's address
   * @param subject the subject line
   * @param template the template name
   * @param variables the values the templates read
   */
  public MailMessage(String to, String subject, String template, Map<String, Object> variables) {
    this(to, subject, template, variables, null);
  }

  /** Leaves the recipient and the variables out, which can hold personal data. */
  @Override
  public String toString() {
    return "MailMessage[template=%s]".formatted(template);
  }
}
