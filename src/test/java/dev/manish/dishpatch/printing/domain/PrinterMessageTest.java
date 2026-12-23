package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The legacy "printer message parsing" cases, plus every message type in the manual. */
class PrinterMessageTest {

  private static final String ID = "Prn60A44CAB3AA720201704201706480179";

  @Test
  void parse_printDone_readsPrinterStateAndTicket() {
    assertThat(PrinterMessage.parse("4;[%s];9800;SimplePrint".formatted(ID)))
        .contains(new PrinterMessage(PrinterMessage.Type.PRINTED, ID, "9800", "SimplePrint"));
  }

  @Test
  void parse_received_stripsTheReceivedSuffix() {
    assertThat(PrinterMessage.parse("3;[%s];9800;SimplePrint-Received\r\n".formatted(ID)))
        .contains(new PrinterMessage(PrinterMessage.Type.RECEIVED, ID, "9800", "SimplePrint"));
  }

  @ParameterizedTest
  @CsvSource({
    "'0;[P1]', OFFLINE, '', ''",
    "'1;[P1];9800;imei;imsi;ip;mac;time;ver;type', ONLINE, 9800, ''",
    "'2;[P1];9820;-70;35;time', HEARTBEAT, 9820, ''",
    "'5;[P1];9800;t-1', TIMED_OUT, 9800, t-1",
    "'7;[P1];9801;x', STATE_CHANGED, 9801, ''",
    "'8;[P1];9800;t-1', DISCARDED, 9800, t-1",
    "'3;P1;9800;t-2', RECEIVED, 9800, t-2",
    "'4;[P1];9800', PRINTED, 9800, ''"
  })
  void parse_eachType_readsItsFields(
      String payload, PrinterMessage.Type type, String state, String ticket) {
    String printerId = "P1";

    assertThat(PrinterMessage.parse(payload))
        .contains(new PrinterMessage(type, printerId, state, ticket));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not a package", "6;[P1];9800", "4", "{\"ok\":true}"})
  void parse_otherTraffic_isEmpty(String payload) {
    assertThat(PrinterMessage.parse(payload)).isEmpty();
  }

  @Test
  void parse_oversizedPayload_isEmpty() {
    assertThat(PrinterMessage.parse("2;[P1];" + "x".repeat(2_000))).isEmpty();
  }

  @Test
  void parse_tooManyFields_isEmpty() {
    assertThat(PrinterMessage.parse("2;[P1]" + ";x".repeat(20))).isEmpty();
  }

  @Test
  void parse_oversizedTicketId_isEmpty() {
    assertThat(PrinterMessage.parse("4;[P1];9800;" + "t".repeat(200))).isEmpty();
  }

  @Test
  void parse_singleBracket_keepsTheField() {
    assertThat(PrinterMessage.parse("0;["))
        .contains(new PrinterMessage(PrinterMessage.Type.OFFLINE, "[", "", ""));
  }
}
