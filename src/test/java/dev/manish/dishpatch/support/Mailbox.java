package dev.manish.dishpatch.support;

import com.icegreen.greenmail.base.GreenMailOperations;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.awaitility.Awaitility;

/**
 * Reads the emails that the application sent to an in-process GreenMail server.
 *
 * <p>Emails are sent by background tasks, so {@link #await} polls until the email arrives.
 */
public final class Mailbox {

  private static final Duration WAIT = Duration.ofSeconds(20);

  private final GreenMailOperations smtp;

  /**
   * Reads from a GreenMail server or JUnit extension.
   *
   * @param smtp the server the application sends to
   */
  public Mailbox(GreenMailOperations smtp) {
    this.smtp = smtp;
  }

  /**
   * Waits for an email with this subject to this address and returns the latest one.
   *
   * @param subject the exact subject
   * @param recipient the address in the To header
   * @return the latest matching email
   */
  public MimeMessage await(String subject, String recipient) {
    return Awaitility.await()
        .atMost(WAIT)
        .until(
            () ->
                Arrays.stream(smtp.getReceivedMessages())
                    .filter(m -> subject.equals(subject(m)) && recipient.equals(to(m)))
                    .reduce((earlier, later) -> later),
            Optional::isPresent)
        .orElseThrow();
  }

  /**
   * Waits for an email with this subject to this address whose text contains a phrase, for when
   * several emails share a subject.
   *
   * @param subject the exact subject
   * @param recipient the address in the To header
   * @param phrase text the plain-text part must contain
   * @return the latest matching email
   */
  public MimeMessage await(String subject, String recipient, String phrase) {
    return Awaitility.await()
        .atMost(WAIT)
        .until(
            () ->
                Arrays.stream(smtp.getReceivedMessages())
                    .filter(m -> subject.equals(subject(m)) && recipient.equals(to(m)))
                    .filter(m -> text(m).contains(phrase))
                    .reduce((earlier, later) -> later),
            Optional::isPresent)
        .orElseThrow();
  }

  /**
   * Counts the emails with this subject to this address so far.
   *
   * @param subject the exact subject
   * @param recipient the address in the To header
   * @return how many arrived
   */
  public long count(String subject, String recipient) {
    return Arrays.stream(smtp.getReceivedMessages())
        .filter(m -> subject.equals(subject(m)) && recipient.equals(to(m)))
        .count();
  }

  /**
   * Returns the plain-text part of an email.
   *
   * @param message the email
   * @return its text, or an empty string when it has none
   */
  public static String text(MimeMessage message) {
    return part(message, "text/plain");
  }

  /**
   * Returns the HTML part of an email.
   *
   * @param message the email
   * @return its HTML, or an empty string when it has none
   */
  public static String html(MimeMessage message) {
    return part(message, "text/html");
  }

  /**
   * Returns the first group of a pattern in a text, such as the token in a link.
   *
   * @param pattern a pattern with one group
   * @param text the text to search
   * @return the group's value
   * @throws AssertionError if the pattern is not found
   */
  public static String find(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    if (!matcher.find()) {
      throw new AssertionError("No match for %s in %s".formatted(pattern, text));
    }
    return matcher.group(1);
  }

  private static String part(Part part, String contentType) {
    try {
      if (part.isMimeType(contentType)) {
        return (String) part.getContent();
      }
      if (part.getContent() instanceof Multipart multipart) {
        for (int i = 0; i < multipart.getCount(); i++) {
          String found = part(multipart.getBodyPart(i), contentType);
          if (!found.isEmpty()) {
            return found;
          }
        }
      }
      return "";
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String subject(MimeMessage message) {
    try {
      return message.getSubject();
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Returns the address an email was sent to.
   *
   * @param message the email
   * @return the first address in its To header
   */
  public static String to(MimeMessage message) {
    try {
      return ((InternetAddress) message.getRecipients(Message.RecipientType.TO)[0]).getAddress();
    } catch (MessagingException e) {
      throw new IllegalStateException(e);
    }
  }
}
