package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Framing checked against the worked examples in the Cloud Printer User Manual V2, section 8.2. */
class PrintFrameTest {

  private static final byte[] HELLO = "Hello, World!\r\n".getBytes(StandardCharsets.US_ASCII);

  @Test
  void job_manualExampleA_matchesTheManualBytes() {
    byte[] frame = PrintFrame.job("SimplePrint", "", HELLO);

    assertThat(HexFormat.of().formatHex(frame))
        .isEqualTo("030053696d706c655072696e740048656c6c6f2c20576f726c64210d0a");
  }

  @Test
  void job_withReplyTopic_writesItBeforeTheTicket() {
    byte[] frame = PrintFrame.job("t-1", "PrintSuccess", new byte[] {0x1b, '@'});

    assertThat(new String(frame, StandardCharsets.US_ASCII))
        .isEqualTo("\u0003PrintSuccess\u0000t-1\u0000\u001b@");
  }

  @Test
  void job_atTheLimit_isAccepted() {
    byte[] content = new byte[PrintFrame.MAX_BYTES - "SimplePrint".length() - 3];

    assertThat(PrintFrame.job("SimplePrint", "", content)).hasSize(PrintFrame.MAX_BYTES);
  }

  @Test
  void job_overTheLimit_isRefusedBeforeSending() {
    byte[] content = new byte[PrintFrame.MAX_BYTES];

    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> PrintFrame.job("SimplePrint", "", content))
        .satisfies(e -> assertThat(e.code()).isEqualTo(PrintingErrorCode.PRINT_JOB_TOO_LARGE))
        .withMessageContaining("Print job too large");
  }

  @ParameterizedTest
  @CsvSource({"'', PrintSuccess", "'a b', PrintSuccess", "t-1, 'Print Success'", "tické, ''"})
  void job_ticketOrTopicThatCouldBreakTheFrame_isRefused(String ticketId, String replyTopic) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> PrintFrame.job(ticketId, replyTopic, HELLO));
  }
}
