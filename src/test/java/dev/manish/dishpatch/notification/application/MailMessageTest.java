package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.support.TestData;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MailMessageTest {

  @Test
  void variables_areCopiedAndCannotChange() {
    Map<String, Object> variables = new HashMap<>(Map.of("name", "Ada"));

    MailMessage message = MailMessage.toTeam(TestData.email(), "Welcome", "welcome", variables);
    variables.put("name", "Bob");

    assertThat(message.variables()).containsEntry("name", "Ada");
    assertThatExceptionOfType(UnsupportedOperationException.class)
        .isThrownBy(() -> message.variables().put("name", "Bob"));
  }

  @Test
  void variables_missing_stayMissingForValidationToRefuse() {
    MailMessage message = MailMessage.toTeam(TestData.email(), "Welcome", "welcome", null);

    assertThat(message.variables()).isNull();
  }
}
