package dev.manish.dishpatch.printing.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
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
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** One ticket at a time waits long for a printer that answers nothing (KAN-507). */
class PrintJobsSilentPrinterTest {

  private static final String SILENT = "PrnSILENT";
  private static final byte[] DOCUMENT = {1};

  private final MqttPrinterConnection connection = mock(MqttPrinterConnection.class);
  private final Replies noReplies = mock(Replies.class);
  private final Replies noAnswer = mock(Replies.class);
  private final Replies printed = mock(Replies.class);
  private final CountDownLatch waiting = new CountDownLatch(1);
  private final CountDownLatch givesUp = new CountDownLatch(1);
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
              Duration.ofSeconds(15),
              1,
              Duration.ofSeconds(90)),
          new SimpleMeterRegistry(),
          Clock.systemUTC());

  @BeforeEach
  void setUp() {
    given(connection.publish(anyString(), any())).willReturn(true);
    given(connection.expect(anyString())).willReturn(printed);
    given(connection.expect("first")).willReturn(noReplies);
    given(connection.expect("second")).willReturn(noAnswer, printed);
    given(printed.next(any()))
        .willReturn(
            Optional.of(
                new PrinterMessage(PrinterMessage.Type.PRINTED, "PRINTER", "9800", "ticket")));
    given(noReplies.next(any()))
        .willAnswer(call -> {
          waiting.countDown();
          givesUp.await();
          return Optional.empty();
        });
  }

  @Test
  void print_whileAnEarlierTicketIsUnanswered_leavesTheNextForLater_andPrintsElsewhere()
      throws Exception {
    final CompletableFuture<PrintOutcome> first =
        CompletableFuture.supplyAsync(() -> jobs.print(SILENT, "first", DOCUMENT));
    // A generous bound: it only stops a broken build from hanging.
    assertThat(waiting.await(30, TimeUnit.SECONDS)).isTrue();

    assertThatThrownBy(() -> jobs.print(SILENT, "second", DOCUMENT))
        .isInstanceOf(PrinterUnansweredException.class);
    verify(connection, times(2)).publish(eq(SILENT), any());
    verify(noAnswer).next(PrintJobs.QUICK_ANSWER);
    assertThat(jobs.print("PrnOTHER", "other", DOCUMENT)).isEqualTo(PrintOutcome.PRINTED);

    givesUp.countDown();
    assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(PrintOutcome.NOT_RECEIVED);
    assertThat(jobs.print(SILENT, "second", DOCUMENT)).isEqualTo(PrintOutcome.PRINTED);
  }

  @Test
  void print_whenThePrinterAnswersAgain_printsAtOnce_thoughAnEarlierTicketStillWaits()
      throws Exception {
    final CompletableFuture<PrintOutcome> first =
        CompletableFuture.supplyAsync(() -> jobs.print(SILENT, "first", DOCUMENT));
    assertThat(waiting.await(30, TimeUnit.SECONDS)).isTrue();

    assertThat(jobs.print(SILENT, "third", DOCUMENT)).isEqualTo(PrintOutcome.PRINTED);

    givesUp.countDown();
    assertThat(first.get(30, TimeUnit.SECONDS)).isEqualTo(PrintOutcome.NOT_RECEIVED);
  }
}
