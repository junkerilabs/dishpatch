package dev.manish.dishpatch.printing.domain;

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A message a cloud printer publishes (Cloud Printer User Manual V2, section 8.2): fields separated
 * by semicolons, the first one the message type, for example {@code 4;[PRN-ID];9800;ticket-1}.
 *
 * @param type what the message reports
 * @param printerId the printer's unique code, without its square brackets
 * @param state the 16-bit status as the printer sent it in hex, or empty
 * @param ticketId the job the message is about, or empty
 */
public record PrinterMessage(Type type, String printerId, String state, String ticketId) {

  private static final Pattern SEPARATOR = Pattern.compile(";");
  private static final String RECEIVED_SUFFIX = "-received";

  // Bounds (KAN-272): a real message is a few dozen characters. Anything larger is not a printer
  // message, and refusing it here keeps a flooding printer out of the queues and the database.
  static final int MAX_PAYLOAD_LENGTH = 1_024;
  private static final int MAX_FIELDS = 16;
  private static final int MAX_ID_LENGTH = 128;

  /** Requires every part. */
  public PrinterMessage {
    requireNonNull(type, "type");
    requireNonNull(printerId, "printerId");
    requireNonNull(state, "state");
    requireNonNull(ticketId, "ticketId");
  }

  /** The kinds of message, by the number that starts them. */
  public enum Type {
    /** 0: the printer went offline. */
    OFFLINE(false),
    /** 1: the printer signed in to the broker. */
    ONLINE(false),
    /** 2: a heartbeat. */
    HEARTBEAT(false),
    /** 3: the printer received a job. */
    RECEIVED(true),
    /** 4: the printer finished printing a job. */
    PRINTED(true),
    /** 5: the printer dropped a job whose deadline passed. */
    TIMED_OUT(true),
    /** 7: the printer's status changed. */
    STATE_CHANGED(false),
    /** 8: the printer dropped a job whose ticket id it had seen before. */
    DISCARDED(true);

    private static final Map<String, Type> BY_CODE =
        Map.of(
            "0",
            OFFLINE,
            "1",
            ONLINE,
            "2",
            HEARTBEAT,
            "3",
            RECEIVED,
            "4",
            PRINTED,
            "5",
            TIMED_OUT,
            "7",
            STATE_CHANGED,
            "8",
            DISCARDED);

    private final boolean aboutJob;

    /** Records whether the type names a job. */
    Type(boolean aboutJob) {
      this.aboutJob = aboutJob;
    }
  }

  /**
   * Reads a published payload. Anything that is not a printer message, such as other traffic on a
   * shared topic, gives an empty result.
   */
  public static Optional<PrinterMessage> parse(String payload) {
    if (payload.length() > MAX_PAYLOAD_LENGTH) {
      return Optional.empty();
    }
    List<String> fields = SEPARATOR.splitAsStream(payload.strip()).toList();
    Type type = Type.BY_CODE.get(fields.getFirst());
    if (type == null || fields.size() < 2 || fields.size() > MAX_FIELDS) {
      return Optional.empty();
    }
    String printerId = stripBrackets(fields.get(1));
    String state = fields.size() > 2 ? fields.get(2) : "";
    String ticketId = type.aboutJob && fields.size() > 3 ? ticketOf(type, fields.get(3)) : "";
    if (printerId.length() > MAX_ID_LENGTH || ticketId.length() > MAX_ID_LENGTH) {
      return Optional.empty();
    }
    return Optional.of(new PrinterMessage(type, printerId, state, ticketId));
  }

  /** A "received" message adds "-Received" to the ticket id. */
  private static String ticketOf(Type type, String field) {
    if (type == Type.RECEIVED && field.toLowerCase(Locale.ROOT).endsWith(RECEIVED_SUFFIX)) {
      return field.substring(0, field.length() - RECEIVED_SUFFIX.length());
    }
    return field;
  }

  /** The printer wraps its code in square brackets. */
  private static String stripBrackets(String field) {
    return field.startsWith("[") && field.endsWith("]")
        ? field.substring(1, field.length() - 1)
        : field;
  }
}
