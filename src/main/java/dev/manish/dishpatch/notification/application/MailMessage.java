package dev.manish.dishpatch.notification.application;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * One email to send.
 *
 * @param guest whether it goes to a guest of the bound restaurant, and so comes from the
 *     restaurant; everything else, to its owners and staff or to operators, comes from the platform
 * @param to the recipient's address
 * @param subject the subject line
 * @param template the template name under {@code templates/mail/}, without extension: {@code
 *     <name>.html} is the HTML part and {@code <name>.txt} the plain-text part
 * @param variables the values the templates read; {@code brandName} is added by the mailer
 * @param replyTo where replies go, or {@code null} for the sender's own address
 */
public record MailMessage(
    boolean guest,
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
   * An email from the bound restaurant to one of its guests.
   *
   * @param to the guest's address
   * @param subject the subject line
   * @param template the template name
   * @param variables the values the templates read
   * @param replyTo where replies go, or {@code null} for the sender's own address
   * @return the message
   */
  public static MailMessage toGuest(
      String to,
      String subject,
      String template,
      Map<String, Object> variables,
      @Nullable String replyTo) {
    return new MailMessage(true, to, subject, template, variables, replyTo);
  }

  /**
   * An email from the platform to a restaurant's team or to an operator, whose replies go to
   * someone else, such as the guest it is about.
   *
   * @param to the recipient's address
   * @param subject the subject line
   * @param template the template name
   * @param variables the values the templates read
   * @param replyTo where replies go, or {@code null} for the platform's address
   * @return the message
   */
  public static MailMessage toTeam(
      String to,
      String subject,
      String template,
      Map<String, Object> variables,
      @Nullable String replyTo) {
    return new MailMessage(false, to, subject, template, variables, replyTo);
  }

  /**
   * An email from the platform to a restaurant's team or to an operator.
   *
   * @param to the recipient's address
   * @param subject the subject line
   * @param template the template name
   * @param variables the values the templates read
   * @return the message
   */
  public static MailMessage toTeam(
      String to, String subject, String template, Map<String, Object> variables) {
    return toTeam(to, subject, template, variables, null);
  }

  /** Leaves the recipient and the variables out, which can hold personal data. */
  @Override
  public String toString() {
    return "MailMessage[template=%s]".formatted(template);
  }
}
