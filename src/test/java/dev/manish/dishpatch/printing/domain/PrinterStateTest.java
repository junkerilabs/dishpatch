package dev.manish.dishpatch.printing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.printing.domain.PrinterState.Connection;
import dev.manish.dishpatch.printing.domain.PrinterState.Problem;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The legacy "STATE decoding" cases, against the bit table in the manual. */
class PrinterStateTest {

  @Test
  void decode_heartbeatOnCellular_hasNoProblems() {
    assertThat(PrinterState.decode("9820"))
        .isEqualTo(new PrinterState(Set.of(), Connection.CELLULAR));
  }

  @Test
  void decode_everyProblemBit_listsEachProblem() {
    assertThat(PrinterState.decode("081f").problems()).containsExactlyInAnyOrder(Problem.values());
  }

  @ParameterizedTest
  @CsvSource({
    "9801, OUT_OF_PAPER",
    "0802, COVER_OPEN",
    "1004, CUTTER_ERROR",
    "1008, OVERHEATED",
    "0010, OTHER_ERROR"
  })
  void decode_oneProblemBit_listsThatProblem(String hex, Problem problem) {
    assertThat(PrinterState.decode(hex).problems()).containsExactly(problem);
  }

  @ParameterizedTest
  @CsvSource({"0800, ETHERNET", "1000, WIFI", "1800, CELLULAR", "8000, UNKNOWN", "A8FF, ETHERNET"})
  void decode_connectionBits_nameTheActiveConnection(String hex, Connection connection) {
    assertThat(PrinterState.decode(hex).connection()).isEqualTo(connection);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "zzzz", "980", "98000", "-980"})
  void decode_malformed_isUnknown(String hex) {
    assertThat(PrinterState.decode(hex)).isEqualTo(PrinterState.UNKNOWN);
  }

  @Test
  void decode_noStatus_isUnknown() {
    assertThat(PrinterState.isWellFormed(null)).isFalse();
    assertThat(PrinterState.decode(null)).isEqualTo(PrinterState.UNKNOWN);
  }
}
