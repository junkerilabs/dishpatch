package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * The binary frame a cloud printer takes on its command topic (Cloud Printer User Manual V2,
 * section 8.1.4): a flag byte, the reply topic ending in a zero byte, the ticket id ending in a
 * zero byte, then the ESC/POS bytes. Only this layout is our own code, because no library knows it.
 */
public final class PrintFrame {

  /** The largest frame the printer accepts. */
  public static final int MAX_BYTES = 16_378;

  /**
   * The most a document may hold so its frame fits in {@link #MAX_BYTES}: what is left after the
   * frame's header, with room for a reply topic of up to 100 characters and a ticket id of up to 64
   * (KAN-271). Longer documents are printed in parts.
   */
  public static final int MAX_DOCUMENT_BYTES = MAX_BYTES - 256;

  /** Ask the printer to report receipt and completion on the reply topic. */
  private static final int REPORT_STATUS = 0x01;

  /** The frame carries a ticket id. */
  private static final int CARRY_TICKET = 0x02;

  /** Static helpers only. */
  private PrintFrame() {}

  /**
   * A print job frame.
   *
   * @param ticketId the job's id, unique per job: the printer silently drops a repeated id
   * @param replyTopic where the printer reports the job; empty means its configured default
   * @param escPos the document to print
   * @throws DomainException with {@link PrintingErrorCode#PRINT_JOB_TOO_LARGE} when the frame would
   *     exceed {@link #MAX_BYTES}
   */
  public static byte[] job(String ticketId, String replyTopic, byte[] escPos) {
    if (ticketId.isEmpty() || !isPlainAscii(ticketId) || !isPlainAscii(replyTopic)) {
      throw new IllegalArgumentException("ticket id and reply topic must be printable ASCII");
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream(escPos.length + 64);
    out.write(REPORT_STATUS | CARRY_TICKET);
    out.writeBytes(replyTopic.getBytes(StandardCharsets.US_ASCII));
    out.write(0);
    out.writeBytes(ticketId.getBytes(StandardCharsets.US_ASCII));
    out.write(0);
    out.writeBytes(escPos);
    if (out.size() > MAX_BYTES) {
      throw new DomainException(
          PrintingErrorCode.PRINT_JOB_TOO_LARGE,
          "The print job is %d bytes; the printer takes at most %d."
              .formatted(out.size(), MAX_BYTES));
    }
    return out.toByteArray();
  }

  /** True for text of printable ASCII characters, so it can never hold the zero terminator. */
  private static boolean isPlainAscii(String text) {
    return text.chars().allMatch(c -> c > 0x20 && c < 0x7f);
  }
}
