package dev.manish.dishpatch.printing.domain;

import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Set;

/**
 * A printer's 16-bit status, as its messages carry it in hex (Cloud Printer User Manual V2, section
 * 8.2): problem bits in the low byte, the active connection in bits 11 and 12.
 *
 * @param problems what is wrong with the printer; empty when it can print
 * @param connection how the printer is connected right now
 */
public record PrinterState(Set<Problem> problems, Connection connection) {

  /** What the status says when the printer sent none, or sent something unreadable. */
  public static final PrinterState UNKNOWN = new PrinterState(Set.of(), Connection.UNKNOWN);

  private static final int CONNECTION_MASK = 0x1800;

  /** Copies the problems. */
  public PrinterState {
    problems = Set.copyOf(problems);
  }

  /** A problem the status bits report. */
  public enum Problem {
    /** Bit 0. */
    OUT_OF_PAPER(0x0001),
    /** Bit 1. */
    COVER_OPEN(0x0002),
    /** Bit 2. */
    CUTTER_ERROR(0x0004),
    /** Bit 3: the print head is too hot. */
    OVERHEATED(0x0008),
    /** Bit 4: any other fault. */
    OTHER_ERROR(0x0010);

    private final int bit;

    /** Binds each problem to its bit. */
    Problem(int bit) {
      this.bit = bit;
    }
  }

  /** The active connection, from bits 11 and 12. */
  public enum Connection {
    /** The status was missing or unreadable, or names no connection. */
    UNKNOWN,
    /** Wired network. */
    ETHERNET,
    /** Wireless network. */
    WIFI,
    /** Mobile network. */
    CELLULAR
  }

  /**
   * Reads a status such as {@code 9801}. Anything that is not four hex digits gives {@link
   * #UNKNOWN}, so a garbled message never reports a false problem.
   */
  public static PrinterState decode(String hex) {
    if (!isWellFormed(hex)) {
      return UNKNOWN;
    }
    int state = HexFormat.fromHexDigits(hex);
    Set<Problem> problems = EnumSet.noneOf(Problem.class);
    for (Problem problem : Problem.values()) {
      if ((state & problem.bit) != 0) {
        problems.add(problem);
      }
    }
    Connection connection =
        switch (state & CONNECTION_MASK) {
          case 0x0800 -> Connection.ETHERNET;
          case 0x1000 -> Connection.WIFI;
          case 0x1800 -> Connection.CELLULAR;
          default -> Connection.UNKNOWN;
        };
    return new PrinterState(problems, connection);
  }

  /** Whether a status is four hex digits, the only form the printers send; null is not. */
  public static boolean isWellFormed(String hex) {
    return hex != null && hex.length() == 4 && hex.chars().allMatch(HexFormat::isHexDigit);
  }
}
