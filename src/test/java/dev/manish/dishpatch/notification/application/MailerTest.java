package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.notification.infrastructure.MailSettings;
import dev.manish.dishpatch.notification.infrastructure.SmtpSenders;
import dev.manish.dishpatch.platform.RestaurantNames;
import dev.manish.dishpatch.support.TestData;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.IContext;

class MailerTest {

  private final JavaMailSender systemSender = mock();
  private final ITemplateEngine templates = mock();
  private final Mailer mailer =
      new Mailer(
          systemSender,
          mock(SmtpSenders.class),
          mock(TenantMailSettingsService.class),
          new MailSettings(TestData.email(), "Dishpatch", false),
          mock(RestaurantNames.class),
          mock(EmailLooks.class),
          templates);

  @Test
  void send_recipientThatIsNotOneAddress_failsBeforeAnythingIsSent() {
    when(systemSender.createMimeMessage()).thenReturn(new MimeMessage((Session) null));
    when(templates.process(anyString(), any(IContext.class))).thenReturn("Hello");
    MailMessage message =
        MailMessage.toTeam(
            TestData.email() + ", " + TestData.email(), "Welcome", "welcome", Map.of());

    assertThatExceptionOfType(MailPreparationException.class)
        .isThrownBy(() -> mailer.send(message));
    verify(systemSender, never()).send(any(MimeMessage.class));
  }

  @Test
  void mailMessage_toString_leavesTheRecipientAndVariablesOut() {
    MailMessage message =
        MailMessage.toTeam(TestData.email(), "Welcome", "welcome", Map.of("name", "Ada"));

    assertThat(message.toString()).isEqualTo("MailMessage[template=welcome]");
  }
}
