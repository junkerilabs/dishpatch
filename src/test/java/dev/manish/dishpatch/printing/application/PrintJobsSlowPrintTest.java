package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import dev.manish.dishpatch.printing.domain.PrintOutcome;
import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection;
import dev.manish.dishpatch.printing.infrastructure.MqttPrinterConnection.Replies;
import dev.manish.dishpatch.printing.infrastructure.PrintingSettings;
import dev.manish.dishpatch.support.TestData;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A printer that confirmed receipt gets several acknowledgement timeouts to print (KAN-286). */
class PrintJobsSlowPrintTest {

  private static final Duration ACK_TIMEOUT = Duration.ofSeconds(5);
  private static final String TICKET = "ticket-1";

  private final MqttPrinterConnection connection = mock(MqttPrinterConnection.class);
  private final Replies replies = mock(Replies.class);
  private final PrintJobs jobs =
      new PrintJobs(
          connection,
          new PrintingSettings(
              true,
              "localhost",
              1883,
              false,
              "worker",
              TestData.password(),
              "PrintSuccess",
              "heartbeat",
              ACK_TIMEOUT,
              1,
              Duration.ofSeconds(90)),
          new SimpleMeterRegistry(),
          Clock.fixed(Instant.parse("2026-12-23T04:00:00Z"), ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    given(connection.expect(anyString())).willReturn(replies);
    given(connection.publish(anyString(), any())).willReturn(true);
    given(replies.next(ACK_TIMEOUT)).willReturn(Optional.of(reply(PrinterMessage.Type.RECEIVED)));
  }

  @Test
  void print_printedWithinFourTimeouts_isPrinted() {
    Duration printing = ACK_TIMEOUT.multipliedBy(PrintJobs.PRINTING_TIMEOUTS);
    given(replies.next(printing)).willReturn(Optional.of(reply(PrinterMessage.Type.PRINTED)));

    assertThat(jobs.print("PrnPRINTER1", TICKET, new byte[] {1})).isEqualTo(PrintOutcome.PRINTED);
    verify(replies).next(printing);
  }

  @Test
  void print_stillNotPrintedAfterFourTimeouts_isReceivedNotPrinted() {
    given(replies.next(ACK_TIMEOUT.multipliedBy(PrintJobs.PRINTING_TIMEOUTS)))
        .willReturn(Optional.empty());

    assertThat(jobs.print("PrnPRINTER1", TICKET, new byte[] {1}))
        .isEqualTo(PrintOutcome.RECEIVED_NOT_PRINTED);
  }

  private static PrinterMessage reply(PrinterMessage.Type type) {
    return new PrinterMessage(type, "PRINTER1", "9800", TICKET);
  }
}
