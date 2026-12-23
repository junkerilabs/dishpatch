package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The parsing the staging check relies on: Mailpit's answers and the printer's claim page. */
class MailpitInboxTest {

  @Test
  void theNewestMessage_isTheFirstInMailpitsSearch() {
    String search =
        """
        {"total":2,"messages":[{"ID":"newest","Subject":"Confirm your email address"},
         {"ID":"older","Subject":"Confirm your email address"}]}
        """;

    assertThat(MailpitInbox.newestId(search)).contains("newest");
    assertThat(MailpitInbox.newestId("{\"total\":0,\"messages\":[]}")).isEmpty();
  }

  @Test
  void theLinksToken_isReadFromTheMessagesText() {
    String message =
        "{\"ID\":\"a\",\"Text\":\"Confirm here: https://app.example.com/verify?token=Ab_9-z\\n\"}";

    String text = MailpitInbox.text(message);

    assertThat(MailpitInbox.find(Pattern.compile("\\?token=([A-Za-z0-9_-]+)"), text))
        .isEqualTo("Ab_9-z");
    assertThatThrownBy(() -> MailpitInbox.find(Pattern.compile("code=(\\d+)"), text))
        .isInstanceOf(AssertionError.class);
  }

  @Test
  void theClaimCode_isReadFromTheNewestClaimPage() {
    List<FakePrinter.Job> jobs =
        List.of(
            job("PRINTER CODE\n11112222\nEnter it in the app"),
            job("Kitchen ticket SC-1 23456789"),
            job("PRINTER CODE\n48201937\nEnter it in the app"));

    assertThat(StagingApiCheck.claimCode(jobs)).contains("48201937");
    assertThat(StagingApiCheck.claimCode(List.of(jobs.get(1)))).isEmpty();
  }

  private static FakePrinter.Job job(String page) {
    return new FakePrinter.Job(
        "PrintSuccess",
        "ticket",
        HexFormat.of().formatHex(page.getBytes(StandardCharsets.ISO_8859_1)),
        null);
  }
}
